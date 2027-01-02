"""Desktop certificate manager for the local photo server (Python 3 + Tkinter)."""

from __future__ import annotations

import hashlib
import ctypes
import base64
from contextlib import closing
from datetime import datetime, timezone
import ipaddress
import os
from pathlib import Path
import re
import secrets
import shutil
import ssl
import sqlite3
import subprocess
import tempfile
import threading
import tkinter as tk
from tkinter import filedialog, messagebox, simpledialog, ttk


SERVER_DIR = Path(__file__).resolve().parent
TLS_DIR = SERVER_DIR / "tls"
ENV_FILE = SERVER_DIR / ".env"
GIT_OPENSSL = Path(r"C:\Program Files\Git\usr\bin\openssl.exe")
GIT_CONFIG = Path(r"C:\Program Files\Git\usr\ssl\openssl.cnf")


def validate_host(value: str, *, allow_bind: bool = False) -> tuple[str, str]:
    host = value.strip()
    if not host or any(c in host for c in "\r\n,= /\\"):
        raise ValueError("Enter one IP address or hostname without a port.")
    try:
        ip = ipaddress.ip_address(host)
        if ip.is_unspecified and not allow_bind:
            raise ValueError("Use the server's actual address, not a bind-all address.")
        return "IP", str(ip)
    except ValueError:
        if ":" in host or re.fullmatch(r"[0-9.]+", host):
            raise ValueError("Enter a valid IP address.") from None
    if len(host) > 253 or not all(re.fullmatch(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?", label) for label in host.split(".")):
        raise ValueError("Enter a valid hostname without a port or wildcard.")
    return "DNS", host.lower()


def find_openssl() -> str:
    for candidate in (os.environ.get("OPENSSL_PATH"), shutil.which("openssl"), str(GIT_OPENSSL)):
        if candidate and (Path(candidate).is_file() or shutil.which(candidate)):
            return candidate
    raise FileNotFoundError("OpenSSL was not found. Install Git for Windows or OpenSSL, or set OPENSSL_PATH.")


def run_openssl(*args: str) -> str:
    env = os.environ.copy()
    if GIT_CONFIG.exists() and "OPENSSL_CONF" not in env:
        env["OPENSSL_CONF"] = str(GIT_CONFIG)
    result = subprocess.run([find_openssl(), *map(str, args)], capture_output=True, text=True,
                            encoding="utf-8", errors="replace", timeout=90, env=env,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    if result.returncode:
        raise RuntimeError("OpenSSL failed: " + (result.stderr.strip()[-1200:] or "unknown error"))
    return result.stdout.strip()


def public_ca_fingerprint(ca_path: Path) -> str:
    data = ca_path.read_text(encoding="ascii")
    if "PRIVATE KEY" in data or data.count("-----BEGIN CERTIFICATE-----") != 1:
        raise ValueError("Choose a file containing exactly one public CA certificate and no private key.")
    der = ssl.PEM_cert_to_DER_cert(data)
    digest = hashlib.sha256(der).hexdigest().upper()
    return ":".join(digest[i:i + 2] for i in range(0, len(digest), 2))


def create_ca(tls_dir: Path) -> tuple[Path, Path]:
    parent = tls_dir / "authorities"
    parent.mkdir(parents=True, exist_ok=True)
    directory = Path(tempfile.mkdtemp(prefix="local-ca-", dir=parent))
    cert, key = directory / "ca.pem", directory / "ca-key.pem"
    run_openssl("req", "-x509", "-newkey", "rsa:3072", "-nodes", "-days", "3650", "-sha256",
                "-keyout", key, "-out", cert, "-subj", "/CN=Gurukripa Photo Studio Local CA",
                "-addext", "basicConstraints=critical,CA:TRUE,pathlen:0",
                "-addext", "keyUsage=critical,keyCertSign,cRLSign", "-addext", "subjectKeyIdentifier=hash")
    public_ca_fingerprint(cert)
    return cert, key


def issue_certificate(tls_dir: Path, ca_cert: Path, ca_key: Path, host: str) -> tuple[Path, Path]:
    kind, host = validate_host(host)
    public_ca_fingerprint(ca_cert)
    if not ca_key.is_file():
        raise FileNotFoundError("The selected CA private key does not exist.")
    parent = tls_dir / "issued"
    parent.mkdir(parents=True, exist_ok=True)
    directory = Path(tempfile.mkdtemp(prefix="server-", dir=parent))
    cert, key, csr, config = (directory / name for name in ("server.pem", "server-key.pem", "server.csr", "extensions.cnf"))
    names = [f"{kind}:{host}"]
    if host != "127.0.0.1": names.append("IP:127.0.0.1")
    if host != "localhost": names.append("DNS:localhost")
    config.write_text("basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\n"
                      "extendedKeyUsage=serverAuth\nsubjectAltName=" + ",".join(names) +
                      "\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid,issuer\n", encoding="ascii")
    run_openssl("req", "-new", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", csr,
                "-subj", "/CN=Gurukripa Photo Server")
    run_openssl("x509", "-req", "-in", csr, "-CA", ca_cert, "-CAkey", ca_key,
                "-set_serial", "0x" + secrets.token_hex(16), "-out", cert, "-days", "365", "-sha256", "-extfile", config)
    run_openssl("verify", "-CAfile", ca_cert, "-verify_ip" if kind == "IP" else "-verify_hostname", host, cert)
    return cert, key


def read_setting(env_path: Path, name: str) -> str:
    if not env_path.exists(): return ""
    matches = [m.group(1).strip().strip('"\'') for line in env_path.read_text(encoding="utf-8-sig").splitlines()
               if (m := re.match(r"^\s*" + re.escape(name) + r"\s*=\s*(.*)$", line))]
    if len(matches) > 1: raise ValueError(f"{name} appears more than once in .env; fix the duplicate before continuing.")
    return matches[0] if matches else ""


def update_settings(env_path: Path, tls_dir: Path, values: dict[str, str]) -> Path:
    if not env_path.is_file(): raise FileNotFoundError("The server .env does not exist. Create it from .env.example first.")
    original = env_path.read_bytes()
    text = original.decode("utf-8-sig")
    newline = "\r\n" if "\r\n" in text else "\n"
    lines = text.splitlines(keepends=True)
    for name, value in values.items():
        if any(c in value for c in "\r\n\""):
            raise ValueError("The selected path or address cannot be written safely to .env.")
        indices = [i for i, line in enumerate(lines) if re.match(r"^\s*" + re.escape(name) + r"\s*=", line)]
        if len(indices) > 1: raise ValueError(f"{name} appears more than once in .env; fix the duplicate first.")
        line = f'{name}="{value}"{newline}'
        if indices: lines[indices[0]] = line
        else:
            if lines and not lines[-1].endswith(("\n", "\r")): lines[-1] += newline
            lines.append(line)
    backups = tls_dir / "config-backups"; backups.mkdir(parents=True, exist_ok=True)
    backup = backups / ("env-" + secrets.token_hex(12) + ".bak")
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode="wb", dir=env_path.parent, prefix=".env-update-", delete=False) as out:
            temporary = Path(out.name)
            out.write(("\ufeff" if original.startswith(b"\xef\xbb\xbf") else "").encode("utf-8"))
            out.write("".join(lines).encode("utf-8")); out.flush(); os.fsync(out.fileno())
        if env_path.read_bytes() != original:
            raise RuntimeError("The server .env changed while it was being read. Review it and try again.")
        if os.name == "nt":
            replace = ctypes.WinDLL("kernel32", use_last_error=True).ReplaceFileW
            replace.argtypes = [ctypes.c_wchar_p, ctypes.c_wchar_p, ctypes.c_wchar_p, ctypes.c_uint32, ctypes.c_void_p, ctypes.c_void_p]
            replace.restype = ctypes.c_int
            if not replace(str(env_path), str(temporary), str(backup), 0, None, None):
                raise ctypes.WinError(ctypes.get_last_error())
        else:
            with os.fdopen(os.open(backup, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as out: out.write(original)
            shutil.copymode(env_path, temporary)
            os.replace(temporary, env_path)
    finally:
        if temporary is not None and temporary.exists(): temporary.unlink()
    return backup


def configure_server(env_path: Path, tls_dir: Path, cert: Path, key: Path, bind_host: str) -> Path:
    _, bind_host = validate_host(bind_host, allow_bind=True)
    if not cert.is_file() or not key.is_file(): raise FileNotFoundError("The certificate or private key is missing.")
    return update_settings(env_path,tls_dir,{"PHOTO_HOST":bind_host,"PHOTO_TLS_CERT":cert.resolve().as_posix(),"PHOTO_TLS_KEY":key.resolve().as_posix()})


def public_key_from_request(csr: Path) -> tuple[str,str]:
    if not csr.is_file() or csr.stat().st_size>64*1024: raise ValueError("Choose a device request under 64 KiB.")
    data=csr.read_bytes()
    if b"PRIVATE KEY" in data: raise ValueError("The request must not contain a private key.")
    run_openssl("req","-in",csr,"-verify","-noout")
    details=run_openssl("req","-in",csr,"-noout","-text")
    if "id-ecPublicKey" not in details or "prime256v1" not in details: raise ValueError("Use a P-256 device request created by the Android app.")
    public=run_openssl("req","-in",csr,"-pubkey","-noout")
    match=re.fullmatch(r"-----BEGIN PUBLIC KEY-----\s*([A-Za-z0-9+/=\s]+)-----END PUBLIC KEY-----",public)
    if not match: raise ValueError("The request does not contain a valid public key.")
    encoded=base64.b64decode("".join(match.group(1).split()),validate=True)
    raw=hashlib.sha256(encoded).hexdigest()
    return raw, ":".join(raw[i:i+2].upper() for i in range(0,len(raw),2))


def database_connection(db_path: Path) -> sqlite3.Connection:
    if not db_path.is_file(): raise FileNotFoundError("The photo database does not exist. Start the updated server first and check the selected database path.")
    connection=sqlite3.connect(db_path.resolve().as_uri()+"?mode=rw",uri=True,timeout=5)
    connection.execute("PRAGMA foreign_keys=ON")
    return connection


def register_device(tls_dir: Path, ca_cert: Path, ca_key: Path, csr: Path, db_path: Path, name: str, expected_key_hash: str) -> tuple[Path,str]:
    name=name.strip()
    if not name or len(name)>80 or any(ord(c)<32 or ord(c)==127 for c in name): raise ValueError("Device name must be 1 to 80 characters without control characters.")
    if not csr.is_file() or csr.stat().st_size>64*1024:raise ValueError("Choose a device request under 64 KiB.")
    request_bytes=csr.read_bytes()
    public_ca_fingerprint(ca_cert)
    if not ca_key.is_file():raise FileNotFoundError("The device CA private key does not exist.")
    parent=tls_dir/"device-certificates";parent.mkdir(parents=True,exist_ok=True)
    directory=Path(tempfile.mkdtemp(prefix="device-",dir=parent))
    certificate=directory/"device.pem";extension=directory/"extensions.cnf";bundle=directory/"device-bundle.pem";saved_request=directory/"request.csr"
    saved_request.write_bytes(request_bytes)
    key_hash,_=public_key_from_request(saved_request)
    if not secrets.compare_digest(key_hash,expected_key_hash): raise ValueError("The request changed after fingerprint confirmation. Review it again.")
    extension.write_text("basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\nextendedKeyUsage=clientAuth\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid,issuer\n",encoding="ascii")
    run_openssl("x509","-req","-in",saved_request,"-CA",ca_cert,"-CAkey",ca_key,"-set_serial","0x"+secrets.token_hex(16),"-out",certificate,"-days","365","-sha256","-extfile",extension)
    run_openssl("verify","-CAfile",ca_cert,"-purpose","sslclient",certificate)
    signed_public=run_openssl("x509","-in",certificate,"-pubkey","-noout")
    request_public=run_openssl("req","-in",saved_request,"-pubkey","-noout")
    if signed_public!=request_public:raise ValueError("Issued certificate does not match the approved request.")
    der=ssl.PEM_cert_to_DER_cert(certificate.read_text(encoding="ascii")); fingerprint=hashlib.sha256(der).hexdigest()
    bundle.write_bytes(certificate.read_bytes()+ca_cert.read_bytes())
    with closing(database_connection(db_path)) as db:
        with db: db.execute("INSERT INTO device_certificates(fingerprint,public_key_hash,name,registered_at,revoked_at) VALUES (?,?,?,?,NULL)",
                            (fingerprint,key_hash,name,datetime.now(timezone.utc).isoformat()))
    return bundle,fingerprint


def revoke_device(db_path: Path, fingerprint: str) -> bool:
    if not re.fullmatch(r"[0-9a-f]{64}",fingerprint):raise ValueError("Invalid device fingerprint.")
    with closing(database_connection(db_path)) as db:
        with db: cursor=db.execute("UPDATE device_certificates SET revoked_at=? WHERE fingerprint=? AND revoked_at IS NULL",(datetime.now(timezone.utc).isoformat(),fingerprint))
        return cursor.rowcount==1


def validate_ca_pair(cert: Path, key: Path) -> str:
    fingerprint=public_ca_fingerprint(cert)
    details=run_openssl("x509","-in",cert,"-noout","-text")
    if "CA:TRUE" not in details:raise ValueError("The selected public certificate is not a CA.")
    run_openssl("verify","-CAfile",cert,cert)
    if run_openssl("x509","-in",cert,"-pubkey","-noout")!=run_openssl("pkey","-in",key,"-pubout"):
        raise ValueError("The CA private key does not match its public certificate.")
    return fingerprint


class DeviceManager(tk.Toplevel):
    def __init__(self, parent) -> None:
        super().__init__(parent);self.title("Manage Android devices");self.geometry("850x600");self.columnconfigure(1,weight=1);self.rowconfigure(5,weight=1)
        ca=read_setting(ENV_FILE,"PHOTO_CLIENT_CA")
        self.ca_cert=tk.StringVar(value=ca);self.ca_key=tk.StringVar(value=str(Path(ca).parent/"ca-key.pem") if ca else "")
        storage=read_setting(ENV_FILE,"PHOTO_STORAGE_DIR")
        if not storage and not re.search(r"(?m)^\s*PHOTO_STORAGE_DIR\s*=",ENV_FILE.read_text(encoding="utf-8-sig") if ENV_FILE.exists() else ""):
            storage=os.environ.get("PHOTO_STORAGE_DIR","")
        storage_path=Path(storage) if storage else SERVER_DIR/"storage"
        if not storage_path.is_absolute():storage_path=SERVER_DIR/storage_path
        self.database=tk.StringVar(value=str(storage_path/"photos.sqlite"))
        ttk.Label(self,text="Each approved phone uses its own key. Verify the request fingerprint with the phone before approving.",wraplength=800).grid(row=0,column=0,columnspan=3,sticky="w",padx=12,pady=8)
        for row,label,var in ((1,"Device CA certificate",self.ca_cert),(2,"Device CA private key",self.ca_key),(3,"Photo database",self.database)):
            ttk.Label(self,text=label).grid(row=row,column=0,sticky="w",padx=12,pady=3);ttk.Entry(self,textvariable=var).grid(row=row,column=1,sticky="ew",padx=5)
            ttk.Button(self,text="Browse",command=lambda selected=var:self.choose(selected)).grid(row=row,column=2,padx=12)
        actions=ttk.Frame(self);actions.grid(row=4,column=0,columnspan=3,sticky="w",padx=12,pady=8)
        for text,fn in (("Create device CA",self.new_ca),("Use device CA in .env",self.apply_ca),("Approve request",self.approve),("Refresh",self.refresh),("Revoke device",self.revoke)):
            ttk.Button(actions,text=text,command=fn).pack(side="left",padx=3)
        self.devices=ttk.Treeview(self,columns=("name","status","fingerprint"),show="headings")
        for name,width in (("name",180),("status",80),("fingerprint",490)):self.devices.heading(name,text=name.title());self.devices.column(name,width=width,anchor="w")
        self.devices.grid(row=5,column=0,columnspan=3,sticky="nsew",padx=12,pady=5)
        ttk.Label(self,text="After setting the device CA, restart the server. Only approved certificates and the API token can access the API.",wraplength=800).grid(row=6,column=0,columnspan=3,sticky="w",padx=12,pady=8)
        self.refresh(silent=True)

    def choose(self,var: tk.StringVar) -> None:
        value=filedialog.askopenfilename(parent=self,title="Choose a file")
        if value:var.set(value)

    def new_ca(self) -> None:
        try:
            cert,key=create_ca(TLS_DIR/"device-auth")
            self.ca_cert.set(str(cert));self.ca_key.set(str(key))
            messagebox.showinfo("Device CA created","A separate device CA was created. Choose 'Use device CA in .env', then restart the server.",parent=self)
        except Exception as error:messagebox.showerror("Could not create device CA",str(error),parent=self)

    def apply_ca(self) -> None:
        try:
            cert,key=Path(self.ca_cert.get()),Path(self.ca_key.get());fingerprint=validate_ca_pair(cert,key)
            server_ca=Path(self.master.ca_cert.get())
            if server_ca.is_file() and public_ca_fingerprint(server_ca)==fingerprint:raise ValueError("Use a separate CA for device identities, not the server's CA.")
            server_cert=read_setting(ENV_FILE,"PHOTO_TLS_CERT")
            if server_cert and Path(server_cert).is_file():
                try:run_openssl("verify","-CAfile",cert,"-purpose","sslserver",server_cert)
                except RuntimeError:pass
                else:raise ValueError("This CA also signs the server certificate. Use a separate device CA.")
            if not messagebox.askyesno("Use this device CA?","After restart, only approved devices signed by this CA can connect. Existing clients without device certificates will stop working. Continue?",parent=self):return
            backup=update_settings(ENV_FILE,TLS_DIR,{"PHOTO_CLIENT_CA":cert.resolve().as_posix()})
            messagebox.showinfo("Device CA configured","Restart the server, then approve each phone's request. The previous .env was backed up at:\n"+str(backup),parent=self)
        except Exception as error:messagebox.showerror("Device CA not configured",str(error),parent=self)

    def approve(self) -> None:
        try:
            csr_name=filedialog.askopenfilename(parent=self,title="Choose the phone's certificate request",filetypes=[("Certificate request","*.csr *.pem"),("All files","*.*")])
            if not csr_name:return
            csr=Path(csr_name);key_hash,fingerprint=public_key_from_request(csr)
            name=simpledialog.askstring("Device name","Enter a name for this phone:",parent=self)
            if name is None:return
            if not messagebox.askyesno("Approve this phone?","Device: "+name+"\n\nPublic-key SHA-256:\n"+fingerprint+"\n\nCompare this fingerprint with the phone. Approve only if they match.",parent=self):return
            cert,key=Path(self.ca_cert.get()),Path(self.ca_key.get());configured=read_setting(ENV_FILE,"PHOTO_CLIENT_CA")
            if not configured or public_ca_fingerprint(Path(configured))!=validate_ca_pair(cert,key):raise ValueError("The selected device CA does not match PHOTO_CLIENT_CA in .env.")
            bundle,_=register_device(TLS_DIR,cert,key,csr,Path(self.database.get()),name,key_hash)
            self.refresh(silent=True)
            messagebox.showinfo("Device approved","Transfer only this public certificate bundle to the same phone and import it there:\n\n"+str(bundle)+"\n\nThe phone's private key remains on the phone.",parent=self)
        except Exception as error:messagebox.showerror("Device not approved",str(error),parent=self)

    def refresh(self,silent: bool=False) -> None:
        try:
            with closing(database_connection(Path(self.database.get()))) as db: rows=db.execute("SELECT fingerprint,name,revoked_at FROM device_certificates ORDER BY name,registered_at").fetchall()
            for item in self.devices.get_children():self.devices.delete(item)
            for fingerprint,name,revoked in rows:self.devices.insert("","end",iid=fingerprint,values=(name,"Revoked" if revoked else "Active",fingerprint))
        except Exception as error:
            if not silent:messagebox.showerror("Cannot load devices",str(error),parent=self)

    def revoke(self) -> None:
        selected=self.devices.selection()
        if not selected:messagebox.showinfo("Choose a device","Select a device first.",parent=self);return
        fingerprint=selected[0];name=self.devices.item(fingerprint,"values")[0]
        if not messagebox.askyesno("Revoke device?","Revoke "+name+"? Its next API request will be rejected. Any request already in progress may still finish.",parent=self):return
        try:
            if not revoke_device(Path(self.database.get()),fingerprint):messagebox.showinfo("No change","The certificate is already revoked or missing.",parent=self)
            self.refresh(silent=True)
        except Exception as error:messagebox.showerror("Could not revoke device",str(error),parent=self)


class CertificateManager(tk.Tk):
    def __init__(self) -> None:
        super().__init__(); self.title("Gurukripa Certificate Manager"); self.geometry("780x650")
        self.ca_cert = tk.StringVar(value=str(TLS_DIR / "ca.pem")); self.ca_key = tk.StringVar(value=str(TLS_DIR / "ca-key.pem"))
        self.cert = tk.StringVar(value=read_setting(ENV_FILE, "PHOTO_TLS_CERT")); self.key = tk.StringVar(value=read_setting(ENV_FILE, "PHOTO_TLS_KEY"))
        current_host = read_setting(ENV_FILE, "PHOTO_HOST") or "127.0.0.1"
        self.host = tk.StringVar(value="" if current_host in ("0.0.0.0", "::") else current_host)
        self.bind = tk.StringVar(value=current_host)
        self.columnconfigure(1, weight=1)
        ttk.Label(self,text="Manage the server certificate",font=("Segoe UI",16,"bold")).grid(row=0,column=0,columnspan=3,sticky="w",padx=12,pady=10)
        ttk.Label(self,text="The CA private key stays on this computer. Import only the public CA certificate into Android.",wraplength=730).grid(row=1,column=0,columnspan=3,sticky="w",padx=12)
        self.path_row(2,"Public CA certificate",self.ca_cert); self.path_row(3,"CA private key",self.ca_key)
        self.path_row(4,"Server certificate",self.cert); self.path_row(5,"Server private key",self.key)
        ttk.Label(self,text="Server address for certificate").grid(row=6,column=0,sticky="w",padx=12,pady=4)
        ttk.Entry(self,textvariable=self.host).grid(row=6,column=1,sticky="ew",padx=5)
        ttk.Label(self,text="Server bind address").grid(row=7,column=0,sticky="w",padx=12,pady=4)
        ttk.Entry(self,textvariable=self.bind).grid(row=7,column=1,sticky="ew",padx=5)
        actions=ttk.Frame(self);actions.grid(row=8,column=0,columnspan=3,sticky="ew",padx=12,pady=8)
        self.buttons=[]
        for label,callback in (("Create new CA",self.new_ca),("Generate server certificate",self.issue),("Inspect certificate",self.inspect),("Export public CA",self.export_ca),("Use in server .env",self.apply)):
            button=ttk.Button(actions,text=label,command=callback);button.pack(side="left",padx=3);self.buttons.append(button)
        ttk.Button(self,text="Manage Android devices",command=lambda:DeviceManager(self)).grid(row=9,column=0,columnspan=3,sticky="w",padx=12,pady=4)
        ttk.Label(self,text="Details / public CA SHA-256 fingerprint:").grid(row=10,column=0,columnspan=3,sticky="w",padx=12)
        self.output=tk.Text(self,height=12,wrap="word",state="disabled");self.output.grid(row=11,column=0,columnspan=3,sticky="nsew",padx=12,pady=4)
        self.rowconfigure(11,weight=1)
        ttk.Label(self,text="The server must be restarted after changing .env. Existing keys and certificates are not overwritten.",wraplength=730).grid(row=12,column=0,columnspan=3,sticky="w",padx=12,pady=6)
        self.ca_cert.trace_add("write",lambda *_:self.show_ca());self.show_ca()

    def path_row(self,row: int,label: str,variable: tk.StringVar) -> None:
        ttk.Label(self,text=label).grid(row=row,column=0,sticky="w",padx=12,pady=4)
        ttk.Entry(self,textvariable=variable).grid(row=row,column=1,sticky="ew",padx=5)
        ttk.Button(self,text="Browse",command=lambda: self.choose_path(variable)).grid(row=row,column=2,padx=12)

    def choose_path(self,variable: tk.StringVar) -> None:
        selected=filedialog.askopenfilename(title="Choose a certificate or key",filetypes=[("PEM files","*.pem *.crt *.cer"),("All files","*.*")])
        if selected: variable.set(selected)

    def display(self,text: str) -> None:
        self.output.configure(state="normal");self.output.delete("1.0","end");self.output.insert("1.0",text);self.output.configure(state="disabled")

    def show_ca(self) -> None:
        try:self.display("Public CA: "+self.ca_cert.get()+"\nSHA-256: "+public_ca_fingerprint(Path(self.ca_cert.get())))
        except Exception:self.display("Select a public CA certificate, then inspect or generate a server certificate.")

    def background(self,work,done) -> None:
        for button in self.buttons: button.configure(state="disabled")
        def run():
            try: result=work();self.after(0,lambda: finish(result,None))
            except Exception as error:
                message=str(error);self.after(0,lambda: finish(None,message))
        def finish(result,error):
            for button in self.buttons: button.configure(state="normal")
            if error: messagebox.showerror("Certificate manager",error,parent=self)
            else: done(result)
        threading.Thread(target=run,daemon=True).start()

    def new_ca(self) -> None:
        self.background(lambda:create_ca(TLS_DIR),lambda result:(self.ca_cert.set(str(result[0])),self.ca_key.set(str(result[1])),self.show_ca(),messagebox.showinfo("CA created","A new CA was created in a separate folder. Import its public certificate into the Android app before using a server certificate signed by it.",parent=self)))

    def issue(self) -> None:
        ca_cert,ca_key,host=Path(self.ca_cert.get()),Path(self.ca_key.get()),self.host.get()
        self.background(lambda:issue_certificate(TLS_DIR,ca_cert,ca_key,host),lambda result:(self.cert.set(str(result[0])),self.key.set(str(result[1])),self.show_ca(),messagebox.showinfo("Certificate created","The new certificate is ready. Choose 'Use in server .env' to activate it, then restart the server.",parent=self)))

    def inspect(self) -> None:
        cert,ca=Path(self.cert.get()),Path(self.ca_cert.get())
        self.background(lambda:run_openssl("x509","-in",cert,"-noout","-subject","-issuer","-dates","-ext","subjectAltName","-fingerprint","-sha256")+"\n\nPublic CA fingerprint:\n"+public_ca_fingerprint(ca),self.display)

    def export_ca(self) -> None:
        try:
            source=Path(self.ca_cert.get()); fingerprint=public_ca_fingerprint(source)
            dest=filedialog.asksaveasfilename(title="Export public CA certificate",defaultextension=".pem",initialfile="gurukripa-ca.pem",filetypes=[("PEM certificate","*.pem")])
            if not dest:return
            with open(dest,"xb") as out:out.write(source.read_bytes())
            self.display("Exported public CA: "+dest+"\nSHA-256: "+fingerprint)
        except FileExistsError:messagebox.showerror("Export cancelled","That file already exists. Choose a different name.",parent=self)
        except Exception as error:messagebox.showerror("Export failed",str(error),parent=self)

    def apply(self) -> None:
        try:
            cert,key,ca=Path(self.cert.get()),Path(self.key.get()),Path(self.ca_cert.get())
            kind,host=validate_host(self.host.get())
            run_openssl("verify","-CAfile",ca,"-verify_ip" if kind=="IP" else "-verify_hostname",host,cert)
            cert_pub=run_openssl("x509","-in",cert,"-pubkey","-noout")
            key_pub=run_openssl("pkey","-in",key,"-pubout")
            if cert_pub!=key_pub:raise ValueError("The private key does not match the selected certificate.")
            backup=configure_server(ENV_FILE,TLS_DIR,cert,key,self.bind.get())
            messagebox.showinfo("Server configuration updated","Restart the photo server to use this certificate. The previous .env was backed up inside the ignored TLS folder.\n\nBackup: "+str(backup),parent=self)
        except Exception as error:messagebox.showerror("Configuration not changed",str(error),parent=self)


if __name__ == "__main__":
    CertificateManager().mainloop()
