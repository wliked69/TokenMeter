"""End-to-end tests with an isolated AVD and a host-only, short-lived HTTP server."""
from device import *
import threading, json, http.server, csv, io
from ui_check import screen_contains

requests=[]
lock=threading.Lock()
active=0
peak=0
behavior='ok'
remote_port=17843
fake='TokenMeterQaDummy'

def ensure_forward():
    source = 'tcp:'+str(remote_port)
    target = 'tcp:'+str(server.server_port)
    routes=adb('reverse','--list')
    if source+' '+target not in routes:
        adb('reverse','--no-rebind',source,target)
    assert source+' '+target in adb('reverse','--list')

class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args): pass
    def body(self, code, data):
        self.send_response(code)
        self.send_header("Content-Type","application/json")
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())
    def do_GET(self):
        assert self.path=='/v1/models'
        print("received local model list request",flush=True)
        self.body(200,{"data":[{"id":"local-speed-51"},{"id":"local-alt"}]})
    def do_POST(self):
        global active,peak
        data=json.loads(self.rfile.read(int(self.headers['Content-length'])))
        assert self.path=='/v1/chat/completions' and data['model']=='local-speed-51'
        assert data['stream'] and data['stream_options']['include_usage']
        assert self.headers['Authorization']=='Bearer '+fake
        with lock:
            active+=1
            peak=max(peak,active)
            requests.append(time.monotonic())
        try:
            if behavior=='failure':
                self.body(401,{"error":{"message":"rejected "+fake}})
                return
            self.send_response(200)
            self.send_header("Content-Type","text/event-stream; charset=utf-8")
            self.end_headers()
            self.wfile.write(b': ping\n\ndata: {"choices":[{"delta":{"role":"assistant"}}]}\n\n')
            self.wfile.flush()
            time.sleep(.22)
            for i in range(11):
                if i: time.sleep(.05 if behavior!='slow' else .6)
                # One initial token followed by ten groups of five, paced at 100 tokens/s.
                content = "首" if i==0 else "流式测试字"
                part=json.dumps({"choices":[{"delta":{"content":content}}],
                                 "usage":{"completion_tokens":1+i*5}},ensure_ascii=False)
                self.wfile.write(('data: '+part+'\n\n').encode('utf-8'))
                self.wfile.flush()
            time.sleep(.1)
            self.wfile.write(b'data: {"choices":[],"usage":{"prompt_tokens":7,"completion_tokens":51}}\n\ndata: [DONE]\n\n')
        except (ConnectionResetError,BrokenPipeError,ConnectionAbortedError): pass
        finally:
            with lock: active-=1

def fill(n, value, screenshot=None):
    edits=[x for x in dump() if x.get('class').endswith('EditText')]
    assert len(edits)>n, [e.get('bounds') for e in edits]
    x,y,x2,y2=map(int,re.findall(r'\d+',edits[n].get('bounds')))
    tap((x+x2)//2,(y+y2)//2,.9)
    if screenshot: snap(screenshot)
    shell('input','keycombination','KEYCODE_CTRL_LEFT','KEYCODE_A')
    key('DEL',.15)
    shell('input','text',value)
    time.sleep(.4)
    if 'mInputShown=true' in shell('dumpsys','input_method'):
        key('BACK',.6)
    time.sleep(.3)
    # No synthetic scrolling is needed if the next field is already visible.
    if n < 4:
        try: swipe(612,759,612,1300,320,.55)
        except RuntimeError: pass

def configure(resume=False):
    addr='http://127.0.0.1:'+str(remote_port)+'/v1'
    if not resume:
        fill(0,addr,'keyboard')
        screen_contains(addr)
        fill(1,fake)
        ensure_forward()
        hit('获取',wait=1.6)
        choices=screen_contains("local-speed-51")
        snap('models')
        hit('local-speed-51',choices)
        screen_contains('local-speed-51')
        fill(4,'5')
    else:
        shell('input','keyevent','KEYCODE_WAKEUP')
        shell('wm','dismiss-keyguard')
        screen_contains('local-speed-51')
    fill(5,'2')
    nodes=screen_contains("共 5 次")
    values=[e.get('text') for e in nodes if e.get('class').endswith('EditText')]
    assert values[0]==addr and values[-2:]==['5','2']
    snap('configured')
    ensure_forward()
    hit('开始测速',nodes,.85)
    snap('receiving',0)
    time.sleep(4.0)
    snap('network_result')
    nodes=screen_contains("接口用量","network_result")
    assert len(requests)==5 and peak==2, (len(requests),peak)
    print('OK 5 requests, 2 concurrent',flush=True)
    nodes=screen_contains('记录 5')
    hit('记录 5',nodes)
    snap('network_history')
    nodes=screen_contains('5 / 5 成功','network_history')
    return nodes

def export(nodes):
    hit('导出 CSV',nodes,1.7)
    snap('export_picker')
    docs=dump()
    button=next((e for e in docs if (e.get("resource-id") or "").endswith(":id/button1") or e.get('text') in ['SAVE','Save','保存']),None)
    if button is None:
        info(docs)
        raise AssertionError("No Save button")
    assert 'documentsui' in button.get("package","")
    x,y,x2,y2=map(int,re.findall(r'\d+',button.get('bounds')))
    tap((x+x2)//2,(y+y2)//2,1.6)
    screen_contains('5 / 5 成功')
    snap('export_done')
    read_saved()

def read_saved():
    files=shell("ls","-t","/sdcard/Download/TokenMeter-*.csv").splitlines()
    assert files and re.fullmatch(r'/sdcard/Download/TokenMeter-\d{8}-\d{6}\.csv',files[0])
    print("Checking newest test export:",files[0],flush=True)
    for _ in range(10):
        data=adb("exec-out","cat",files[0],binary=True)
        if data.count(b'\n')>=6: break
        time.sleep(.75)
    raw=data.decode('utf-8-sig')
    assert fake not in raw and "流式测试" not in raw and "深海生物" not in raw
    rows=list(csv.DictReader(io.StringIO(raw)))
    assert len(rows)==5
    assert all(r['输出_token']=='51' and r['输入_token']=='7' for r in rows)
    assert all(int(r['正文批数']) >= 4 and r['生成速度依据']=='用量差' for r in rows)
    nums=[float(r['生成_tok_s']) for r in rows]
    print('CSV OK: 5 rows', nums, flush=True)
    assert all(65<x<135 for x in nums), nums
    (OUT/'loopback.csv').write_bytes(data)

def cancel_and_fail():
    global behavior
    before=len(requests)
    behavior='slow'
    ensure_forward()
    hit('开始测速',wait=.85)
    tap(360,1417,.95)
    nodes=screen_contains('已停止')
    assert len(requests)-before==2, len(requests)
    snap('stopped')
    print('OK stopped queue after 2/5',flush=True)
    behavior='failure'
    hit('配置',nodes)
    ensure_forward()
    hit('开始测速',wait=1.25)
    nodes=screen_contains('401')
    assert not any(fake in e.get('text','') for e in nodes)
    snap('failure')
    print("OK HTTP 401 and redaction",flush=True)

if __name__=='__main__':
    verify()
    server=http.server.ThreadingHTTPServer(('127.0.0.1',0),Handler)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    ensure_forward()
    try:
        if 'saved' in sys.argv:
            read_saved()
            shell('input','keyevent','KEYCODE_WAKEUP')
            shell('wm','dismiss-keyguard')
            screen_contains('5 / 5 成功')
            snap('export_done')
        else:
            if 'resume' not in sys.argv: start('install' in sys.argv)
            export(configure('resume' in sys.argv))
        cancel_and_fail()
    except Exception:
        snap('http_failed')
        info(dump('http_failed'))
        raise
    finally:
        if 'tcp:'+str(remote_port)+' tcp:'+str(server.server_port) in adb('reverse','--list'):
            adb('reverse','--remove','tcp:'+str(remote_port))
        server.shutdown()
        server.server_close()
