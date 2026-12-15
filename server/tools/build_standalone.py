# Запуск из корня репозитория: python server/tools/build_standalone.py server/src/main/resources/web ORBIT.html
"""Собирает автономный ORBIT.html: страница, скрипты, стили и все файлы art/ в одном файле.
Открывается двойным щелчком без сервера (демо-режим: данные хранятся в браузере)."""
import base64, json, os, re, sys
site, out = sys.argv[1], sys.argv[2]
mime = {'.jpg': 'image/jpeg', '.mp3': 'audio/mpeg', '.mp4': 'video/mp4', '.woff': 'font/woff'}
def data(name):
    ext = os.path.splitext(name)[1]
    return 'data:%s;base64,%s' % (mime[ext], base64.b64encode(open(os.path.join(site, 'art', name), 'rb').read()).decode())
html = open(os.path.join(site, 'index.html'), encoding='utf-8').read()
css = open(os.path.join(site, 'style.css'), encoding='utf-8').read()
html = html.replace('<link rel="stylesheet" href="style.css">', '<style>' + css + '</style>')
html = re.sub(r"url\(art/([\w.]+\.woff)\)", lambda m: 'url(' + data(m.group(1)) + ')', html)
for js in ['api.js', 'tour.js', 'gramo.js', 'app.js']:
    code = open(os.path.join(site, js), encoding='utf-8').read().replace('</script', '<\\/script')
    html = html.replace('<script src="%s"></script>' % js, '<script>' + code + '</script>')
files = {n: data(n) for n in sorted(os.listdir(os.path.join(site, 'art'))) if not n.endswith('.woff')}
boot = '<script>window.ORBIT_PREVIEW=true;window.orbitFiles=' + json.dumps(files) + '</script>'
html = html.replace('<head>', '<head>' + boot, 1)
open(out, 'w', encoding='utf-8').write(html)
print(out, round(os.path.getsize(out) / 1e6, 1), 'MB')
