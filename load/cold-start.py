"""How long the first request to a new Lambda copy takes, with and without SnapStart.

Sends COUNT requests at the same moment to a load stack nobody has used for a while, so each
one needs a copy of its own. `live` is the published version, which starts from a snapshot;
`$LATEST` is the same code without one. Lambda's own report says which calls were cold.

    AWS_PROFILE=... uv run --with 'boto3[crt]' load/cold-start.py [COUNT]
"""
import base64
import json
import statistics
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor

import boto3
from botocore.config import Config

COUNT = int(sys.argv[1]) if len(sys.argv) > 1 else 25
STACK = "brutshop-load"
REGION = "ap-south-1"
START_LIMIT = 10_000  # ms Lambda gives a copy to start

stack = boto3.client("cloudformation", region_name=REGION).describe_stacks(StackName=STACK)["Stacks"][0]
function = next(o["OutputValue"] for o in stack["Outputs"] if o["OutputKey"] == "ApiFunction")
client = boto3.client(
    "lambda", region_name=REGION,
    config=Config(max_pool_connections=COUNT, read_timeout=120, retries={"total_max_attempts": 1}),
)
EVENT = json.dumps({
    "version": "2.0", "routeKey": "ANY /{proxy+}", "rawPath": "/api/products", "rawQueryString": "page=0&size=12",
    "headers": {"host": "load", "x-origin-secret": stack["StackId"].split("/")[-1], "x-client-ip": "10.0.0.1"},
    "queryStringParameters": {"page": "0", "size": "12"},
    "requestContext": {
        "stage": "$default", "requestId": "cold", "domainName": "load", "accountId": "0", "apiId": "load",
        "http": {"method": "GET", "path": "/api/products", "protocol": "HTTP/1.1", "sourceIp": "10.0.0.1", "userAgent": "load"},
    },
    "isBase64Encoded": False,
})


def call(qualifier, gate):
    gate.wait()
    began = time.perf_counter()
    answer = client.invoke(FunctionName=function, Qualifier=qualifier, Payload=EVENT, LogType="Tail")
    waited = (time.perf_counter() - began) * 1000
    status = json.loads(answer["Payload"].read()).get("statusCode")
    metrics = {}
    for line in base64.b64decode(answer["LogResult"]).decode().splitlines():
        if '"platform.report"' in line:
            metrics = json.loads(line)["record"]["metrics"]
    start = metrics.get("restoreDurationMs", metrics.get("initDurationMs"))
    handler = metrics["durationMs"]
    # A start that takes over 10 s is stopped and begun again as part of the request. The
    # report then has no start time, only a request that took seconds instead of milliseconds.
    if start is None and handler > START_LIMIT / 4:
        start = START_LIMIT
    return {"status": status, "waited": waited, "start": start, "handler": handler}


def show(label, rows):
    if not rows:
        return print(f"{label}: none")
    for name, values in (
        ("start + request, inside Lambda", [(r["start"] or 0) + r["handler"] for r in rows]),
        ("  of which start", [r["start"] or 0 for r in rows]),
        ("seen by the caller", [r["waited"] for r in rows]),
    ):
        values.sort()
        p95 = values[max(0, -(-95 * len(values) // 100) - 1)]
        print(f"{label:<22}{len(rows):>4}  {name:<32} median {statistics.median(values):7.0f}  p95 {p95:7.0f}  min {values[0]:7.0f}  max {values[-1]:7.0f} ms")


for qualifier, label in (("live", "SnapStart"), ("$LATEST", "no SnapStart")):
    rows = []
    for _ in range(2):  # the second round finds the copies of the first one warm
        gate = threading.Barrier(COUNT)
        with ThreadPoolExecutor(COUNT) as pool:
            rows += pool.map(lambda _: call(qualifier, gate), range(COUNT))
    bad = [r["status"] for r in rows if r["status"] != 200]
    if bad:
        print(f"{label}: left out {len(bad)} failed calls: {bad}")
    rows = [r for r in rows if r["status"] == 200]
    show(f"{label}, cold", [r for r in rows if r["start"] is not None])
    show(f"{label}, warm", [r for r in rows if r["start"] is None])
