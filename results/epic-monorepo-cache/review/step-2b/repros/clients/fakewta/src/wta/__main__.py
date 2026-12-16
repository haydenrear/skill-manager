import json, os, sys
case = os.environ.get("FAKE_CASE", "WTA-USAGE-INVALID")
print(json.dumps({"wta": 1, "verb": sys.argv[1], "outcome": "refused", "exit_code": 20,
  "cases": [{"id": case, "class": "refusal", "severity": "refuses-valid-use", "title": "t", "subject": "argv", "detail": "unrecognized arguments: --check", "remedy": "r"}], "result": {}}))
sys.exit(20)
