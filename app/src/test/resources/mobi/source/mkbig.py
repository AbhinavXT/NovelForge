import zipfile
src=zipfile.ZipFile('in.epub')
out=zipfile.ZipFile('big.epub','w')
for i in src.infolist():
    data=src.read(i.filename)
    if i.filename=='OEBPS/c2.xhtml':
        paras=''.join(f'<p>Paragraph number {k} of the long chapter, filler words to pad it out a bit more and more.</p>' for k in range(1800))
        data=data.decode().replace('</body>',paras+'<p id="endmark">The very end of the long chapter.</p></body>').encode()
    if i.filename=='OEBPS/c1.xhtml':
        data=data.decode().replace('<p>An <i>','<p><a href="c2.xhtml#endmark">jump</a> An <i>').encode()
    out.writestr(i.filename,data,zipfile.ZIP_STORED if i.filename=='mimetype' else zipfile.ZIP_DEFLATED)
out.close()
