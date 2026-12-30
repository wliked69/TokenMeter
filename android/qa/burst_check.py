"""Replay a long wait followed by two large SSE deliveries in the dedicated QA AVD."""
from device import *
from ui_check import screen_contains
from http_check import fill
import http.server, json, threading

port = 'tcp:17846'
done = threading.Event()

class Replay(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args): pass
    def event(self, data):
        self.wfile.write(('data: '+json.dumps(data,ensure_ascii=False)+'\n\n').encode())
        self.wfile.flush()
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        assert self.path == '/v1/chat/completions' and body['stream'] and body['model']=='local-burst'
        self.send_response(200)
        self.send_header('Content-Type','text/event-stream')
        self.end_headers()
        time.sleep(35.154)
        for size in (750,961):
            self.event({'choices':[{'delta':{'content':'文'*size}}]})
            time.sleep(1.693 if size == 750 else .213)
        self.event({'choices':[], 'usage':{'prompt_tokens':69,'completion_tokens':1261}})
        self.wfile.write(b'data: [DONE]\n\n')
        self.wfile.flush()
        done.set()

if __name__ == '__main__':
    verify()
    start('install' in sys.argv)
    assert 'versionName='+VERSION in shell('dumpsys','package',PKG)
    with http.server.ThreadingHTTPServer(('127.0.0.1',0),Replay) as server:
        threading.Thread(target=server.serve_forever,daemon=True).start()
        target = 'tcp:'+str(server.server_port)
        try:
            addr = 'http://127.0.0.1:17846/v1'
            fill(0,addr)
            screen_contains(addr)
            fill(2,'local-burst')
            fill(3,'2048')
            nodes=screen_contains('local-burst')
            values=[e.get('text') for e in nodes if e.get('class').endswith('EditText')]
            assert values[0]==addr and values[2:4]==['local-burst','2048']
            adb('reverse','--no-rebind',port,target)
            hit('开始测速',nodes,.8)
            assert done.wait(60), 'Local replay did not finish'
            time.sleep(1.5)
            nodes=screen_contains('1711 字符','burst')
            snap('burst')
            texts=[e.get('text','') for e in nodes if e.get('text')]
            assert texts.index('端到端速度') < texts.index('生成速度')
            assert any(re.fullmatch(r'3[234]\.\d',t) for t in texts), texts
            assert '—' in texts and any('集中返回' in t and '750' in t for t in texts),texts
            assert '744.1' not in texts
            print('OK burst: primary card is end-to-end, generation unavailable',flush=True)
            hit('记录 1',nodes)
            screen_contains('集中返回','burst_history')
            snap('burst_history')
        except Exception:
            snap('burst_failed')
            info(dump('burst_failed'))
            raise
        finally:
            if port+' '+target in adb('reverse','--list'): adb('reverse','--remove',port)
            server.shutdown()
