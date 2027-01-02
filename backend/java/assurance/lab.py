"""Shared start of the Phase 06 checks: the packaged services and FastAPI on their own disposable databases. See README.md."""
import os
import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'contracts'))

import stack as contract  # noqa: E402
from stack import SERVICES, Stack  # noqa: E402

JAVA_SIDE = (*SERVICES, 'worker')


class Lab(Stack):
    """The contract stack with an optional limit to some processors and additional settings for the Java services."""

    def __init__(self, logs=None, cpu=None, settings=(), profiles=(), jvm=(), heap=None):
        super().__init__(logs)
        self.cpu, self.settings, self.profiles, self.more, self.heap = cpu, tuple(settings), tuple(profiles), tuple(jvm), heap
        self.specs = {}

    def start(self, name, command, cwd, env):
        if self.heap and command[0] == 'java':
            command = [f'-Xmx{self.heap}' if part.startswith('-Xmx') else part for part in command]
        if self.cpu is not None and shutil.which('taskset'):
            command = ['taskset', '-c', str(self.cpu), *command]
        self.specs[name] = (command, cwd, env)
        super().start(name, command, cwd, env)

    def java(self, name, profile, *args, jvm=(), **env):
        profile = ','.join(part for part in (profile, *self.profiles) if part)
        extra = [part.replace('{name}', name) for part in self.settings]
        # A later setting replaces an earlier one with the same name. Spring would join both values.
        chosen = {part.split('=', 1)[0]: part for part in (*args, *extra)}
        super().java(name, profile, *chosen.values(), jvm=(*jvm, *self.more), **env)

    def restart(self, name, pattern=r'Tomcat started on port (\d+)'):
        """Start a stopped service again on the port that the others already know."""
        command, cwd, env = self.specs[name]
        port = self.ports[name]
        command = [f'--server.port={port}' if part == '--server.port=0' else part for part in command]
        super().start(name, command, cwd, env)
        self.wait(name, pattern)


def memory(pid):
    """Resident memory in MB."""
    for line in Path(f'/proc/{pid}/status').read_text().splitlines():
        if line.startswith('VmRSS'):
            return int(line.split()[1]) // 1024
    return 0


def seconds(pid):
    """Processor seconds used so far."""
    fields = Path(f'/proc/{pid}/stat').read_text().rsplit(')', 1)[1].split()
    return (int(fields[11]) + int(fields[12])) / os.sysconf('SC_CLK_TCK')
