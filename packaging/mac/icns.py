"""PNG 한 장으로 맥 앱 아이콘(icns)을 만든다.  사용: icns.py <원본.png> <결과.icns>"""
import io, struct, sys
from PIL import Image

src = Image.open(sys.argv[1]).convert("RGBA")
chunks = b""
for kind, size in ((b"icp4", 16), (b"icp5", 32), (b"icp6", 64), (b"ic07", 128), (b"ic08", 256), (b"ic09", 512), (b"ic10", 1024)):
    buf = io.BytesIO()
    src.resize((size, size), Image.LANCZOS).save(buf, "PNG")
    data = buf.getvalue()
    chunks += kind + struct.pack(">I", len(data) + 8) + data
open(sys.argv[2], "wb").write(b"icns" + struct.pack(">I", len(chunks) + 8) + chunks)
