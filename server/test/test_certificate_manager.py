import importlib.util
import base64
from contextlib import closing
import socket
import ssl
import sqlite3
import tempfile
import threading
import unittest
from pathlib import Path


spec = importlib.util.spec_from_file_location("certificate_manager", Path(__file__).resolve().parents[1] / "certificate_manager.py")
manager = importlib.util.module_from_spec(spec)
spec.loader.exec_module(manager)


class CertificateManagerTests(unittest.TestCase):
    def test_rejects_invalid_or_bind_all_certificate_names(self):
        for name in ("", "0.0.0.0", "192.168.1.5:443", "host\nsubjectAltName=DNS:other", "*.example.com", "999.1.1.1"):
            with self.subTest(name=name), self.assertRaises(ValueError): manager.validate_host(name)
        self.assertEqual(("IP", "192.168.1.18"), manager.validate_host("192.168.1.18"))
        self.assertEqual(("IP", "0.0.0.0"), manager.validate_host("0.0.0.0", allow_bind=True))

    def test_env_update_keeps_token_and_backups_original(self):
        with tempfile.TemporaryDirectory(prefix="photo-cert-test-") as tmp:
            root = Path(tmp); env = root / ".env"; tls = root / "tls"; tls.mkdir()
            original = b'# comment\r\nPHOTO_API_TOKEN=private-example\r\nPHOTO_HOST=127.0.0.1\r\nPHOTO_TLS_CERT=\r\nPHOTO_TLS_KEY=\r\n'
            env.write_bytes(original); cert = root / "server.pem"; key = root / "key.pem"
            cert.write_bytes(b"certificate"); key.write_bytes(b"key")
            backup = manager.configure_server(env, tls, cert, key, "192.168.1.18")
            self.assertEqual(original, backup.read_bytes())
            text = env.read_text(encoding="utf-8")
            self.assertIn("PHOTO_API_TOKEN=private-example", text)
            self.assertIn('PHOTO_HOST="192.168.1.18"', text)
            self.assertIn(cert.as_posix(), text)
            self.assertEqual("192.168.1.18", manager.read_setting(env, "PHOTO_HOST"))

    def test_duplicate_settings_are_rejected_without_changes(self):
        with tempfile.TemporaryDirectory(prefix="photo-cert-test-") as tmp:
            root = Path(tmp); env = root / ".env"; tls = root / "tls"; tls.mkdir()
            original = b"PHOTO_HOST=one\nPHOTO_HOST=two\n"; env.write_bytes(original)
            cert = root / "cert.pem"; key = root / "key.pem"; cert.touch(); key.touch()
            with self.assertRaises(ValueError): manager.configure_server(env, tls, cert, key, "127.0.0.1")
            self.assertEqual(original, env.read_bytes())

    def test_create_and_issue_new_certificates_without_overwrite(self):
        with tempfile.TemporaryDirectory(prefix="photo-cert-test-") as tmp:
            root = Path(tmp); ca, ca_key = manager.create_ca(root)
            fingerprint = manager.public_ca_fingerprint(ca)
            self.assertEqual(95, len(fingerprint))
            first, first_key = manager.issue_certificate(root, ca, ca_key, "127.0.0.1")
            first_bytes = first.read_bytes()
            second, second_key = manager.issue_certificate(root, ca, ca_key, "localhost")
            self.assertNotEqual(first, second); self.assertNotEqual(first_key, second_key)
            self.assertEqual(first_bytes, first.read_bytes())
            self.assertIn("OK", manager.run_openssl("verify", "-CAfile", ca, "-verify_ip", "127.0.0.1", first))
            with self.assertRaises(RuntimeError): manager.run_openssl("verify", "-CAfile", ca, "-verify_hostname", "wrong.example", first)
            self.assertNotIn("PRIVATE KEY", ca.read_text(encoding="ascii"))
            server_context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); server_context.load_cert_chain(str(first), str(first_key))
            with socket.socket() as listener:
                listener.bind(("127.0.0.1", 0)); listener.listen(3); listener.settimeout(5); port=listener.getsockname()[1]
                def serve():
                    for _ in range(3):
                        try:
                            connection, _ = listener.accept()
                            with connection, server_context.wrap_socket(connection, server_side=True) as peer:
                                peer.recv(1); peer.sendall(b"y")
                        except (ssl.SSLError, OSError): pass
                thread=threading.Thread(target=serve,daemon=True); thread.start()
                trusted=ssl.create_default_context(cafile=str(ca))
                with socket.create_connection(("127.0.0.1",port),timeout=5) as connection, trusted.wrap_socket(connection,server_hostname="127.0.0.1") as peer:
                    peer.sendall(b"x"); self.assertEqual(b"y",peer.recv(1))
                with self.assertRaises(ssl.SSLCertVerificationError):
                    with socket.create_connection(("127.0.0.1",port),timeout=5) as connection: trusted.wrap_socket(connection,server_hostname="wrong.example")
                with self.assertRaises(ssl.SSLCertVerificationError):
                    with socket.create_connection(("127.0.0.1",port),timeout=5) as connection: ssl.create_default_context().wrap_socket(connection,server_hostname="127.0.0.1")
                thread.join(timeout=5); self.assertFalse(thread.is_alive())

    def test_approves_phone_request_without_exporting_private_key_and_revokes(self):
        with tempfile.TemporaryDirectory(prefix="photo-device-test-") as tmp:
            root=Path(tmp); ca,ca_key=manager.create_ca(root); database=root/"photos.sqlite"
            with closing(sqlite3.connect(database)) as db:
                with db:
                    db.execute("CREATE TABLE device_certificates(fingerprint TEXT PRIMARY KEY,public_key_hash TEXT NOT NULL,name TEXT NOT NULL,registered_at TEXT NOT NULL,revoked_at TEXT)")
                    db.execute("CREATE UNIQUE INDEX device_active_public_key ON device_certificates(public_key_hash) WHERE revoked_at IS NULL")
            def make_request(name):
                key=root/(name+"-private.pem");request=root/(name+".csr")
                manager.run_openssl("req","-new","-newkey","ec","-pkeyopt","ec_paramgen_curve:P-256","-nodes","-keyout",key,"-out",request,"-subj","/CN=Device")
                return request
            request=make_request("phone-a");other=make_request("phone-b")
            key_hash,fingerprint=manager.public_key_from_request(request);self.assertEqual(95,len(fingerprint))
            body=b"".join(line for line in request.read_bytes().splitlines() if not line.startswith(b"-----"));der=bytearray(base64.b64decode(body));der[-1]^=1
            bad=root/"tampered.csr";bad.write_bytes(b"-----BEGIN CERTIFICATE REQUEST-----\n"+base64.encodebytes(der)+b"-----END CERTIFICATE REQUEST-----\n")
            with self.assertRaises((RuntimeError,ValueError)):manager.public_key_from_request(bad)
            with self.assertRaises(ValueError):manager.register_device(root,ca,ca_key,other,database,"Wrong request",key_hash)
            bundle,cert_hash=manager.register_device(root,ca,ca_key,request,database,"Phone A",key_hash)
            self.assertEqual(2,bundle.read_bytes().count(b"-----BEGIN CERTIFICATE-----"));self.assertNotIn(b"PRIVATE KEY",bundle.read_bytes())
            with closing(sqlite3.connect(database)) as db:self.assertEqual(("Phone A",None),db.execute("SELECT name,revoked_at FROM device_certificates WHERE fingerprint=?",(cert_hash,)).fetchone())
            with self.assertRaises(sqlite3.IntegrityError):manager.register_device(root,ca,ca_key,request,database,"Duplicate",key_hash)
            self.assertTrue(manager.revoke_device(database,cert_hash));self.assertFalse(manager.revoke_device(database,cert_hash))
            _,renewed=manager.register_device(root,ca,ca_key,request,database,"Phone A renewed",key_hash)
            self.assertNotEqual(cert_hash,renewed)


if __name__ == "__main__": unittest.main()
