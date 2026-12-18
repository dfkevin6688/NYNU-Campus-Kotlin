import os

bind = "127.0.0.1:" + os.environ.get("NYNU_PORT", "8781")
workers = 2
threads = 4
worker_class = "gthread"
backlog = 1024
timeout = 60
graceful_timeout = 30
keepalive = 5
max_requests = 20000
max_requests_jitter = 500
accesslog = None
errorlog = "-"
loglevel = "warning"
control_socket_disable = True
forwarded_allow_ips = "127.0.0.1"
