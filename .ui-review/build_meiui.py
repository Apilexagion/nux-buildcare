from pathlib import Path
from hashlib import sha256
from html.parser import HTMLParser
import re
import json

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / '电竞工程整改_多角色实操演示_V5.6.html'
OUTPUT = ROOT / '电竞工程整改_多角色实操演示_V5.6_MeiUI.html'
source_bytes = SOURCE.read_bytes()
source = source_bytes.decode('utf-8')
css = Path(__file__).with_name('meiui.css').read_text(encoding='utf-8')

def icon(paths, name=''):
    return f'<svg class="mei-icon {name}" viewBox="0 0 24 24" aria-hidden="true">{paths}</svg>'

overview = icon('<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/>')
flow = icon('<rect x="8" y="2" width="8" height="5" rx="1"/><rect x="2" y="17" width="8" height="5" rx="1"/><rect x="14" y="17" width="8" height="5" rx="1"/><path d="M12 7v5M6 17v-5h12v5"/>')
note = icon('<path d="M8 3H5a1 1 0 0 0-1 1v16a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1V4a1 1 0 0 0-1-1h-3"/><rect x="8" y="2" width="8" height="4" rx="1"/><path d="M8 11h8M8 15h8"/>')
phone = icon('<rect x="5" y="2" width="14" height="20" rx="2"/><path d="M10 5h4M11 19h2"/>')
moon = icon('<path d="M20.5 14.5A9 9 0 0 1 9.5 3.5a9 9 0 1 0 11 11Z"/>', 'mei-moon')
sun = icon('<circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5 19 19M19 5l-1.5 1.5M6.5 17.5 5 19"/>', 'mei-sun')

sidebar = f'''<a class="mei-skip" href="#mei-phone">跳转到手机实操</a>
<aside class="mei-sidebar" aria-label="演示区导航">
  <div class="mei-logo"><div class="mei-logo-mark" aria-hidden="true">工</div><div><strong>工程整改</strong><small>质量与售后管理</small></div></div>
  <nav class="mei-nav" aria-label="页面区域">
    <div class="mei-nav-label">演示工作台</div>
    <a class="mei-current" href="#mei-workspace" aria-current="page" title="多角色实操">{overview}<span>多角色实操</span></a>
    <div class="mei-nav-divider"></div>
    <div class="mei-nav-label">当前演示</div>
    <a href="#mei-flow" title="业务流程">{flow}<span>业务流程</span></a>
    <a href="#explain" title="权限与说明">{note}<span>权限与说明</span></a>
    <a href="#mei-phone" title="手机实操">{phone}<span>手机实操</span></a>
  </nav>
  <div class="mei-sidebar-foot"><strong>整改 · 隐蔽 · 售后</strong>多角色协作，过程留痕<br>V5.6 · 交互演示</div>
</aside>'''
heading = '''<section class="mei-page-heading" id="mei-workspace" aria-label="演示工作台">
<div><div class="mei-breadcrumb"><span>工程管理</span><span aria-hidden="true">/</span><span>交互演示</span></div><h1>多角色实操</h1><p>切换身份查看业务流程，在手机预览中完成操作。</p></div><span class="mei-demo-badge">本地演示</span></section>'''
theme = f'<label class="mei-theme" title="切换深色主题"><input type="checkbox" id="mei-theme" aria-label="深色主题">{moon}{sun}</label>'

result = source.replace('</head>', '<style id="meiui-theme">\n' + css + '\n</style></head>', 1)
result = result.replace('<body><div class="shell">', '<body>\n' + sidebar + '\n<div class="shell">', 1)
result = result.replace('ENGINEERING QUALITY / LIVE DEMO', '多角色实操演示 · V5.6', 1)
result = result.replace('<div class="tools"><label for="role">', '<div class="tools">' + theme + '<label for="role">', 1)
result = result.replace('</header><div class="statebar"', '</header>\n' + heading + '\n<div class="statebar"', 1)
result = result.replace('<section class="flowpanel">', '<section class="flowpanel" id="mei-flow" aria-label="业务流程">', 1)
result = result.replace('id="flowgraph" viewBox=', 'id="flowgraph" preserveAspectRatio="xMidYMin slice" viewBox=', 1)
result = result.replace('<aside class="phonearea">', '<aside class="phonearea" id="mei-phone" aria-label="手机实操">', 1)
result = result.replace('<title>电竞工程整改 · 多角色实操原型 V5.6</title>', '<title>电竞工程整改 · 多角色实操 V5.6 · MeiUI</title>', 1)

# 原业务脚本逐字节比对；原 ID 及业务事件属性必须全部保留。
scripts = lambda text: re.findall(r'<script\b[^>]*>.*?</script>', text, re.S)
assert scripts(source) == scripts(result), '业务脚本发生变化'
class BusinessParser(HTMLParser):
    def __init__(self):
        super().__init__()
        self.ids, self.actions = [], []
    def handle_starttag(self, tag, attrs):
        for key, value in attrs:
            if key == 'id': self.ids.append(value)
            if key.startswith('data-') or key.startswith('on'):
                self.actions.append((tag, key, value))
old, new = BusinessParser(), BusinessParser()
old.feed(source); new.feed(result)
assert set(old.ids).issubset(set(new.ids)), '原页面 ID 缺失'
assert len(new.ids) == len(set(new.ids)), '出现重复 ID'
assert old.actions == new.actions, '业务事件属性发生变化'
assert SOURCE.read_bytes() == source_bytes, '原文件被修改'
OUTPUT.write_bytes(result.encode('utf-8'))
report = {
    'original_sha256': sha256(source_bytes).hexdigest(),
    'output_sha256': sha256(OUTPUT.read_bytes()).hexdigest(),
    'scripts_unchanged': True, 'original_ids_retained': True,
    'business_event_attributes_unchanged': True, 'output': str(OUTPUT)
}
Path(__file__).with_name('integrity.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
print(json.dumps(report, ensure_ascii=False, indent=2))
