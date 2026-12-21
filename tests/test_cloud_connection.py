import unittest
from unittest.mock import Mock, patch

import requests

from Backend.cloud import Cloud
from diary_bridge import Diary


class CloudConnectionTests(unittest.TestCase):
    def test_manual_retry_checks_dropbox_without_syncing(self):
        diary = Diary.__new__(Diary)
        diary.locked = False
        diary.cloud_configured = True
        diary.cloud = Mock(connect=False)
        credentials = dict(DROPBOX_APP_KEY="", DROPBOX_REFRESH_TOKEN="",
                           DROPBOX_ACCESS_TOKEN="test", DROPBOX_APP_SECRET="")
        with patch("Backend.dropbox_disk.load_dropbox_credentials", return_value=credentials), \
                patch("Backend.dropbox_disk.dropbox.Dropbox") as factory:
            probe = factory.return_value.files_list_folder
            probe.side_effect = [requests.Timeout("private"), Mock()]
            failed = diary.dispatch("check_dropbox", {})
            self.assertFalse(failed["connected"])
            self.assertNotIn("private", failed["message"])
            self.assertFalse(diary.cloud.connect)
            self.assertTrue(diary.dispatch("check_dropbox", {})["connected"])
            self.assertTrue(diary.cloud.connect)
            self.assertEqual(probe.call_count, 2)
            probe.assert_called_with("", limit=1)
            self.assertEqual(factory.call_args.kwargs["timeout"], 5)
            self.assertEqual(factory.call_args.kwargs["max_retries_on_error"], 0)
            self.assertEqual(factory.return_value.close.call_count, 2)
            diary.cloud.alg_for_start_app.assert_not_called()
            diary.cloud.request_upload.assert_not_called()

    def test_checks_website_without_dropbox_credentials(self):
        cloud = Cloud.__new__(Cloud)
        with patch("Backend.cloud.requests.get") as get, \
                patch("Backend.cloud.DropboxDisk") as disk:
            self.assertTrue(cloud.check_connect())
            get.assert_called_once_with("https://dropbox.com", timeout=5, stream=True)
            get.return_value.__enter__.return_value.raise_for_status.assert_called_once_with()
            get.return_value.__exit__.assert_called_once()
            disk.assert_not_called()

    def test_network_failures_switch_to_offline_mode(self):
        cloud = Cloud.__new__(Cloud)
        for error in (requests.Timeout, requests.ConnectionError):
            with self.subTest(error=error), \
                    patch("Backend.cloud.requests.get", side_effect=error):
                self.assertFalse(cloud.check_connect())

    def test_http_failure_switches_to_offline_mode_and_closes_response(self):
        cloud = Cloud.__new__(Cloud)
        with patch("Backend.cloud.requests.get") as get:
            response = get.return_value.__enter__.return_value
            response.raise_for_status.side_effect = requests.HTTPError
            self.assertFalse(cloud.check_connect())
            get.return_value.__exit__.assert_called_once()


if __name__ == "__main__":
    unittest.main()
