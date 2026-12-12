import contextlib
import io
import subprocess
import unittest
from unittest.mock import Mock, call

from maven_fixture_install_retry import PACKS, PLUGIN, command, main, retryable

RATE = (f"[ERROR] Plugin {PLUGIN}:3.1.4 or one of its dependencies could not be resolved:\n"
        f"[ERROR] Could not transfer artifact {PLUGIN}:pom:3.1.4 from/to central "
        "(https://repo.maven.apache.org/maven2): status code: 429\n")
PACK = "healthcore-pack-hie"


class FixtureInstallRetryTest(unittest.TestCase):
    def exercise(self, outcomes):
        run = Mock(side_effect=[subprocess.CompletedProcess(command(PACK), code, stdout=log)
                                for code, log in outcomes])
        sleep = Mock()
        with contextlib.redirect_stdout(io.StringIO()) as log:
            status = main(PACK, run, sleep)
        for invocation in run.call_args_list:
            self.assertEqual(command(PACK), invocation.args[0])
        return status, run, sleep, log.getvalue()

    def test_exact_original_install_command_for_all_packs(self):
        self.assertEqual(8, len(PACKS))
        for pack in PACKS:
            self.assertEqual(["mvn", "-B", "-ntp", "install", "-DskipTests", "-pl",
                              f"healthcore-bom,packs/{pack},healthcore-testing", "-am"], command(pack))
        with self.assertRaises(ValueError):
            command("unknown")

    def test_success_never_retries(self):
        status, run, sleep, _ = self.exercise([(0, "BUILD SUCCESS\n")])
        self.assertEqual((0, 1), (status, run.call_count))
        sleep.assert_not_called()

    def test_observed_failure_then_success_retains_logs(self):
        status, run, sleep, log = self.exercise([(1, RATE), (0, "BUILD SUCCESS\n")])
        self.assertEqual((0, 2), (status, run.call_count))
        sleep.assert_called_once_with(30)
        self.assertIn(RATE, log)
        self.assertIn("BUILD SUCCESS", log)

    def test_persistent_rate_limit_fails(self):
        status, run, sleep, log = self.exercise([(1, RATE)] * 3)
        self.assertEqual((1, 3), (status, run.call_count))
        self.assertEqual([call(30), call(60)], sleep.call_args_list)
        self.assertEqual(3, log.count(RATE))

    def test_unrelated_failures_and_mixed_compile_failure_are_not_retried(self):
        for log in ("[ERROR] invalid POM", RATE + "[ERROR] Failed to execute goal compiler:compile\n",
                    RATE.replace("429", "403"), RATE.replace("repo.maven.apache.org", "example.invalid"),
                    RATE.replace("maven-install-plugin", "maven-compiler-plugin"), RATE.splitlines()[1]):
            with self.subTest(log=log):
                self.assertFalse(retryable(log))
                status, run, sleep, _ = self.exercise([(7, log)])
                self.assertEqual((7, 1), (status, run.call_count))
                sleep.assert_not_called()

    def test_new_failure_after_retry_stays_failed(self):
        status, run, sleep, _ = self.exercise([(1, RATE), (2, "[ERROR] invalid POM")])
        self.assertEqual((2, 2), (status, run.call_count))
        sleep.assert_called_once_with(30)

    def test_interruption_never_retries_even_with_rate_limit_output(self):
        status, run, sleep, _ = self.exercise([(-15, RATE)])
        self.assertEqual((143, 1), (status, run.call_count))
        sleep.assert_not_called()


if __name__ == "__main__":
    unittest.main()
