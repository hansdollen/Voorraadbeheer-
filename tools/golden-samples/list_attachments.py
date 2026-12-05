# implements: [T19, N7] — voorbereiding golden set met publieke en fictieve voorbeeldfacturen (geen echte facturen van de praktijk)
import sys
from pypdf import PdfReader
r = PdfReader(sys.argv[1])
for name, data in r.attachments.items():
    print("##", name, len(data[0]))
    if len(sys.argv) > 2:
        open(sys.argv[2], "wb").write(data[0])
