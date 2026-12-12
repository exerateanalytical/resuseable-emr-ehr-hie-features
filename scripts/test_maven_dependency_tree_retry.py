import contextlib
import io
import subprocess
import unittest
from unittest.mock import Mock, call

from maven_dependency_tree_retry import COMMAND, central_rate_limited, main

RATE_LIMIT = ("[ERROR] Could not transfer artifact example:plugin:pom:1 from/to central "
              "(https://repo.maven.apache.org/maven2): status code: 429, "
              "reason phrase: Too Many Requests (429)\n")


def result(code, output):
    return subprocess.CompletedProcess(COMMAND, code, stdout=output)


class DependencyTreeRetryTest(unittest.TestCase):
    def exercise(self, outcomes):
        runner = Mock(side_effect=outcomes)
        sleeper = Mock()
        with contextlib.redirect_stdout(io.StringIO()) as log:
            code = main(runner, sleeper)
        for invocation in runner.call_args_list:
            self.assertEqual(COMMAND, invocation.args[0])
        return code, runner, sleeper, log.getvalue()

    def test_preflight_uses_exact_plugin_coordinates_on_every_attempt(self):
        _, runner, _, _ = self.exercise([result(1, RATE_LIMIT), result(0, "BUILD SUCCESS\n")])
        expected = ["mvn", "-B", "-ntp",
                    "org.apache.maven.plugins:maven-dependency-plugin:3.7.0:tree",
                    "-DoutputFile=target/dependency-tree.txt"]
        self.assertEqual(2, runner.call_count)
        for invocation in runner.call_args_list:
            self.assertEqual(expected, invocation.args[0])

    def test_success_does_not_retry(self):
        code, runner, sleeper, _ = self.exercise([result(0, "BUILD SUCCESS\n")])
        self.assertEqual(0, code)
        self.assertEqual(1, runner.call_count)
        sleeper.assert_not_called()

    def test_rate_limit_then_success_preserves_failure_output(self):
        code, runner, sleeper, output = self.exercise([result(1, RATE_LIMIT), result(0, "BUILD SUCCESS\n")])
        self.assertEqual(0, code)
        self.assertEqual(2, runner.call_count)
        sleeper.assert_called_once_with(30)
        self.assertIn(RATE_LIMIT, output)
        self.assertIn("BUILD SUCCESS", output)

    def test_persistent_rate_limit_exhausts_budget(self):
        code, runner, sleeper, output = self.exercise([result(1, RATE_LIMIT)] * 3)
        self.assertEqual(1, code)
        self.assertEqual(3, runner.call_count)
        self.assertEqual([call(30), call(60)], sleeper.call_args_list)
        self.assertEqual(3, output.count(RATE_LIMIT))

    def test_non_rate_limit_failure_is_not_retried(self):
        code, runner, sleeper, _ = self.exercise([result(7, "[ERROR] dependency convergence failed\n")])
        self.assertEqual(7, code)
        self.assertEqual(1, runner.call_count)
        sleeper.assert_not_called()

    def test_non_rate_limit_after_retry_fails_immediately(self):
        code, runner, sleeper, _ = self.exercise([result(1, RATE_LIMIT), result(2, "[ERROR] invalid POM\n")])
        self.assertEqual(2, code)
        self.assertEqual(2, runner.call_count)
        sleeper.assert_called_once_with(30)

    def test_warning_and_other_host_do_not_trigger_retry(self):
        self.assertFalse(central_rate_limited(RATE_LIMIT.replace("[ERROR]", "[WARNING]")))
        self.assertFalse(central_rate_limited(RATE_LIMIT.replace("repo.maven.apache.org", "example.invalid")))
        self.assertFalse(central_rate_limited(RATE_LIMIT.replace("429", "403")))

    def test_signalled_process_returns_nonzero(self):
        code, runner, sleeper, _ = self.exercise([result(-15, "")])
        self.assertEqual(143, code)
        self.assertEqual(1, runner.call_count)
        sleeper.assert_not_called()


if __name__ == "__main__":
    unittest.main()
