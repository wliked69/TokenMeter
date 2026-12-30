from device import *

def screen_contains(text, name=None):
    for _ in range(3):
        nodes=dump(name)
        texts=[e.get('text','') for e in nodes]
        if any(text in s for s in texts): break
        time.sleep(.5)
    assert any(text in s for s in texts), (text,texts)
    print('OK',text,flush=True)
    return nodes

def demo_usage(name=None):
    nodes=screen_contains("记录 1")
    if find('128',nodes) is None:
        # Three-button navigation can put the count just below the visible area.
        swipe(430,1190,430,962,420)
    nodes=screen_contains('128',name)
    assert find("32",nodes) is not None
    return nodes

def demo_and_tabs():
    nodes=screen_contains("离线演示")
    hit('离线演示',nodes,.98)
    snap('live',0)
    time.sleep(5.5)
    snap('demo')
    nodes=demo_usage('demo')
    hit('正文预览',nodes)
    snap('preview')
    nodes=screen_contains('【离线演示】')
    hit('接收曲线',nodes)
    tap(393,1040)
    snap('cursor')
    nodes=screen_contains('记录 1')
    hit('记录 1',nodes)
    snap('records')
    nodes=screen_contains('导出 CSV')
    hit('清空',nodes)
    nodes=screen_contains('清空测速记录')
    hit('取消',nodes)
    nodes=screen_contains('配置')
    hit('配置',nodes)
    hit('切换接口')
    snap('protocol')
    nodes=screen_contains('Claude · Messages')
    hit('Claude · Messages',nodes)
    nodes=screen_contains('api.anthropic.com')
    hit('切换接口',nodes)
    hit('OpenAI 兼容 · Chat Completions')
    hit('高级选项')
    snap('options')
    screen_contains("请求超时")
    key('BACK')
    hit('指标说明')
    snap('help')
    key('BACK')
    hit('开始测速')
    snap('validation')

def layout():
    shell('cmd','uimode','night','yes')
    time.sleep(1.8)
    snap('dark')
    nodes=screen_contains('记录 1')
    hit('输出',nodes)
    snap('dark_output')
    shell('cmd','window','user-rotation','lock','1')
    time.sleep(2.6)
    snap('landscape')
    screen_contains("接收曲线")
    shell('cmd','window','user-rotation','lock','0')
    shell('cmd','uimode','night','no')
    time.sleep(2.6)
    snap('rotate_back')
    demo_usage()

if __name__ == '__main__':
    verify()
    start('install' in sys.argv)
    assert 'versionName='+VERSION in shell('dumpsys','package',PKG)
    snap('start')
    try:
        demo_and_tabs()
        layout()
        hit('配置')
        tap(246,871,2.1)
        snap('ime')
        if 'mInputShown=true' in shell('dumpsys','input_method'):
            key('BACK',.8)
        shell('wm','size','640x1360')
        time.sleep(2.4)
        snap('compact')
        screen_contains('开始测速')
        shell('wm','size','1440x1920')
        time.sleep(2.5)
        snap('tablet')
        screen_contains('接口配置')
        print("UI checks complete")
    except Exception:
        snap('failed')
        info(dump('failed'))
        raise
    finally:
        shell('wm','size','reset')
        shell('cmd','window','user-rotation','lock','0')
        shell('cmd','uimode','night','no')
