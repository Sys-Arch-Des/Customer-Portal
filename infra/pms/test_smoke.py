import io
import json
import unittest
from argparse import Namespace
from contextlib import redirect_stdout
from datetime import date, timedelta
from unittest.mock import patch

import smoke


class JointSmokeTest(unittest.TestCase):
    def setUp(self):
        self.args = Namespace(search="search", booking="booking", room="room-101",
                              platform=smoke.PROVIDERS[0], check_in=date.today() + timedelta(days=5),
                              check_out=date.today() + timedelta(days=7))
        self.mounts = [dict(Type="bind", Source=path, Destination=path, RW=False) for path in smoke.FILES]
        self.info = dict(group="platform-14.booking", assigned=True)
        self.room = dict(room=dict(platformId=self.args.platform, entityId=self.args.room),
                         capacity=2, availableQuantity=1, priceHintPerNight=dict(amount=60, currency="USD"))
        self.requests = []

    def docker(self, *cmd):
        if cmd[0] == "inspect":
            return json.dumps(self.mounts)
        self.assertEqual(cmd[0], "exec")
        if cmd[2] == "sh":
            self.assertEqual(cmd[4], smoke.CHECK_CLIENT)
            return ""
        self.assertEqual(cmd[2], "curl")
        url = cmd[-1]
        self.requests.append(url)
        if url.endswith("/actuator/health"):
            return '{"status":"UP"}'
        if url.endswith("/actuator/info"):
            return json.dumps({"pmsBooking": self.info})
        return json.dumps({"data": self.room})

    def check(self):
        with patch.object(smoke, "docker", self.docker), redirect_stdout(io.StringIO()):
            smoke.run(self.args)

    def test_checks_only_health_assignment_and_scoped_room(self):
        for provider in smoke.PROVIDERS:
            self.args.platform = self.room["room"]["platformId"] = provider
            self.requests.clear()
            self.check()
            self.assertEqual(len(self.requests), 4)
            self.assertIn(f":8002/api/v1/rooms/room-101?platformId={provider}&", self.requests[-1])

    def test_writable_mount_stops_before_http(self):
        self.mounts[1]["RW"] = True
        with self.assertRaisesRegex(ValueError, "read-only"):
            self.check()
        self.assertEqual(self.requests, [])

    def test_stale_consumer_stops_before_room_lookup(self):
        self.info["assigned"] = False
        with self.assertRaisesRegex(ValueError, "assignment"):
            self.check()
        self.assertEqual(len(self.requests), 3)

    def test_other_provider_with_same_room_id_fails(self):
        self.room["room"]["platformId"] = smoke.PROVIDERS[1]
        with self.assertRaisesRegex(ValueError, "provider"):
            self.check()

    def test_unavailable_room_and_wrong_currency_fail(self):
        self.room["availableQuantity"] = 0
        with self.assertRaisesRegex(ValueError, "availability"):
            self.check()
        self.room["priceHintPerNight"]["currency"] = "VND"
        with self.assertRaisesRegex(ValueError, "USD"):
            self.check()

    def test_invalid_stay_stops_before_http(self):
        self.args.check_out = self.args.check_in
        with self.assertRaisesRegex(ValueError, "nights"):
            self.check()
        self.assertEqual(self.requests, [])
