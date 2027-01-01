"""Replay a synthetic watch-page challenge without contacting YouTube."""
import json
import os

page = 'ytInitialPlayerResponse={"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Confirm you are not a bot"}};'
status = json.loads(page.split("=", 1)[1][:-1])["playabilityStatus"]
assert status["status"] == "LOGIN_REQUIRED" and "bot" in status["reason"]
# preview.19: each failed video waits 30 min, but another is eligible after 60s.
blocked = {}
for minute in range(30):
    video = next(i for i in range(30) if blocked.get(i, 0) <= minute)
    blocked[video] = minute + 30
assert len(blocked) == 30
print("preview.19 simulated: 30 challenged videos in 30 minutes")
# Feed the same page into the production parser and scheduler in RequestPacingTest.
with open(os.environ["GITHUB_ENV"], "a") as out:
    print("CHALLENGE_PAGE=" + page, file=out)
