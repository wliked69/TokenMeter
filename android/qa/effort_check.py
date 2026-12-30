"""Verify automatic effort and an empty reply on a loopback-only Chat endpoint."""
from device import *
from ui_check import screen_contains
from http_check import fill
import http.server, json, threading

port = 'tcp:17847'
requests = []

class Replay(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args): pass
    def event(self, data):
        self.wfile.write(('data: '+json.dumps(data, ensure_ascii=False)+'\n\n').encode())
        self.wfile.flush()

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        requests.append(body)
        assert self.path == '/v1/chat/completions' and body['stream']
        assert body['model'] == 'gemini-4-hydrogen' and body['reasoning_effort'] == 'low'
        assert body['max_tokens'] == 5120 and self.headers.get('Authorization') is None
        self.send_response(200)
        self.send_header('Content-Type','text/event-stream')
        self.end_headers()
        if len(requests) == 1:
            self.event({'choices':[{'delta':{},'finish_reason':'length'}],
                        'usage':{'prompt_tokens':69,'completion_tokens':0}})
        else:
            for i in range(10):
                self.event({'choices':[{'delta':{'content':'正文'}}], 'usage':{'completion_tokens':2*(i+1)}})
                time.sleep(.06)
            self.event({'choices':[{'delta':{},'finish_reason':'stop'}],
                        'usage':{'prompt_tokens':69,'completion_tokens':20}})
        self.wfile.write(b'data: [DONE]\n\n')
        self.wfile.flush()

if __name__ == '__main__':
    verify()
    start('install' in sys.argv)
    assert 'versionName='+VERSION in shell('dumpsys','package',PKG)
    with http.server.ThreadingHTTPServer(('127.0.0.1',0), Replay) as server:
        threading.Thread(target=server.serve_forever,daemon=True).start()
        target = 'tcp:'+str(server.server_port)
        try:
            addr = 'http://127.0.0.1:17847/v1'
            fill(0,addr)
            screen_contains(addr)
            fill(2,'gemini-4-hydrogen')
            fill(3,'5120')
            nodes = screen_contains('gemini-4-hydrogen')
            values = [e.get('text') for e in nodes if e.get('class').endswith('EditText')]
            assert values[0] == addr and values[2:4] == ['gemini-4-hydrogen','5120']
            adb('reverse','--no-rebind',port,target)
            hit('开始测速',nodes,2)
            nodes = screen_contains('LENGTH','effort_empty')
            assert len(requests) == 1 and any('0 token' in e.get('text','') for e in nodes)
            snap('effort_empty')
            assert any('low' in e.get('text','') for e in nodes)
            hit('开始测速',nodes,2)
            nodes = screen_contains('接口用量','effort_ok')
            assert len(requests) == 2 and any('20 字符' in e.get('text','') for e in nodes)
            snap('effort_ok')
            print('OK automatic low, cap 5120, one HTTP request per tap, then successful stream',flush=True)
        except Exception:
            snap('effort_failed')
            info(dump('effort_failed'))
            raise
        finally:
            if port+' '+target in adb('reverse','--list'): adb('reverse','--remove',port)
            server.shutdown()
