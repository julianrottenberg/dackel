"""The part of check.sh that runs on the test network. Prints PASS or FAIL for each check."""
import json
import os
import sys
import urllib.error
import urllib.request

STACK = sys.argv[1]
TOKEN = os.environ["NOD_TOKEN"]
ID = "00000000-0000-4000-8000-000000000"
failed = []


def call(url, token=None, body=None):
    request = urllib.request.Request(url, data=body and json.dumps(body).encode())
    request.add_header("Host", "localhost:4310")
    request.add_header("Content-Type", "application/json")
    if token:
        request.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return response.status, json.load(response)
    except urllib.error.HTTPError as error:
        return error.code, None


def nod(path, token=TOKEN):
    return call(f"http://{STACK}-nod:4310{path}", token)


def check(name, test):
    try:
        result = test()
    except Exception as error:  # a check that could not run has failed
        result, name = False, f"{name}: {error!r}"
    print("PASS" if result else "FAIL", name)
    if not result:
        failed.append(name)


def message(number):
    status, found = nod(f"/api/messages/around/{ID}{number}")
    return next(m for m in found if m["id"] == ID + number)


def stub_answers():
    ask = {"messages": [{"role": "user", "content": "Hello"}]}
    _, answer = call(f"http://{STACK}-model:8000/v1/chat/completions", body=ask)
    return answer["choices"][0]["message"]["content"] == "Done."


state = nod("/api/state")[1] or {}
check("/api/state answers with the token", lambda: nod("/api/state")[0] == 200)
check("/api/state refuses another token", lambda: nod("/api/state", "x" * 64)[0] == 401)
check("/api/state refuses no token", lambda: nod("/api/state", None)[0] == 401)
check("Nod has a model", lambda: state["configuration"]["llmReady"] is True)
check("the model stub answers", stub_answers)
check("message 002 has its text and reaction", lambda: (message("002")["text"], message("002")["reaction"])
      == ("Here is a short summary: three open points and one decision.", "👍"))
check("the approval is pending", lambda: (message("003")["approval"]["id"], message("003")["approval"]["state"])
      == (ID + "501", "pending"))
check("the question waits for a choice", lambda: ID + "004" in state["pendingAnswerChoiceMessageIds"])
check("the question has its interaction", lambda: message("004")["interaction"]["id"] == ID + "401")
check("the security code is asked for", lambda: [r["id"] for r in state["verificationRequests"]] == [ID + "801"])
check("the task is open", lambda: ID + "601" in [t["id"] for t in state["tasks"]])
sys.exit(1 if failed else 0)
