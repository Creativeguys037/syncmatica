"""Prepare pinned Fabric build inputs from a local mods folder or their public distribution URLs."""
import hashlib
import io
from pathlib import Path
import sys
from urllib.request import Request, urlopen
from zipfile import ZipFile

LOCAL = Path(sys.argv[1]) if len(sys.argv)>1 else None
LIBS = Path(__file__).resolve().parent / "libs"
LIBS.mkdir(exist_ok=True)
CDN = "https://cdn.modrinth.com/data/"

def fetch(url, digest, dest=None):
    name = url.rsplit("/",1)[1].replace("%2B","+")
    choices = [dest] if dest else []
    if LOCAL:
        choices.extend((LOCAL/name, LOCAL/(name+".disabled")))
    for path in choices:
        if path.is_file() and hashlib.sha256(path.read_bytes()).hexdigest().upper()==digest:
            data = path.read_bytes()
            break
    else:
        req = Request(url, headers={"User-Agent":"Creativeguys037/syncmatica-materials/2"})
        with urlopen(req,timeout=90) as response:
            data = response.read()
    if hashlib.sha256(data).hexdigest().upper()!=digest:
        raise ValueError("Checksum mismatch for " + name)
    if dest:
        dest.parent.mkdir(parents=True,exist_ok=True)
        dest.write_bytes(data)
    return data

def extract(data, prefixes):
    with ZipFile(io.BytesIO(data)) as archive:
        for prefix in prefixes:
            names = [n for n in archive.namelist() if n.startswith("META-INF/jars/"+prefix+"-") and n.endswith(".jar")]
            if len(names)!=1:
                raise ValueError("Expected one nested module for "+prefix)
            (LIBS / Path(names[0]).name).write_bytes(archive.read(names[0]))

yarn = "net/fabricmc/yarn/1.21.1+build.3/"
for classifier, checksum in [
    ("v2","4EC570889585CB958B7D3C9DD94CE4064B16AB797DFFEC152BC8486C59A4010B"),
    ("constants","C6DEADA2FAC53B8EA6523DBDA77597B128006674616F140F04DF23264C6D1AA3")]:
    path = yarn+"yarn-1.21.1+build.3-"+classifier+".jar"
    fetch("https://maven.fabricmc.net/"+path,checksum,LIBS/"repo"/path)
for path, checksum in [
    ("bEpr0Arc/versions/o7i8oi1Z/litematica-fabric-1.21-0.19.61.jar","81B66009D4E0868E9E3E2E1593E0942BA0C651DDD8300586AE1FFBD227B6BA24"),
    ("GcWjdA9I/versions/C99LEy6r/malilib-fabric-1.21-0.21.10.jar","FED24701279ED7D55EA9E1BCE9D4528E3F679EF9883C1AB7FB7A8C6A3FCD2915")]:
    fetch(CDN+path,checksum,LIBS/Path(path).name)
extract(fetch(CDN+"P7dR8mSH/versions/xAFIszFy/fabric-api-0.116.19%2B1.21.1.jar",
    "45EAEA339DA225D036151F1781566FD57359679F565E4677E040E448617DB86D"),
    ["fabric-api-base","fabric-networking-api-v1","fabric-rendering-v1","fabric-lifecycle-events-v1","fabric-events-interaction-v0"])
extract(fetch(CDN+"bfneejKo/versions/5tVZej2i/syncmatica-fabric-1.21-0.3.14-sakura.5.jar",
    "90D7ECB611D612AFC6CC0F83BFD144B38D5958228ABC784969D773CE8E90294C"),["fabric-permissions-api"])
