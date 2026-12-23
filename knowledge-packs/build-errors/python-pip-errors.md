# Python and pip errors
keywords: python, python3, pip, pip3, venv, virtualenv, virtual environment, requirements.txt, poetry, pytest, modulenotfounderror, no module named, externally-managed-environment, could not find a version that satisfies the requirement, no matching distribution found, certificate_verify_failed, ssl, python: not found, pip_index_url, errore python, ambiente virtuale

- One virtual environment per build, in the workspace:
  `sh 'python3 -m venv .venv && . .venv/bin/activate && pip install -r requirements.txt && pytest'`. Every `sh` step
  is a new shell: activate it in the same `sh`, or call `.venv/bin/python` and `.venv/bin/pip` directly.
- `error: externally-managed-environment`: the operating system's Python (Debian 12, Ubuntu 23.04 and later) refuses
  `pip install` outside a virtual environment. Use a venv as above, not `--break-system-packages`.
- `ModuleNotFoundError: No module named 'x'`: the package is not installed in the Python that runs, often because
  `pip` and `python` belong to different environments: use `python -m pip install ...`.
- `Could not find a version that satisfies the requirement x==1.2` / `No matching distribution found`: that version
  does not exist for this Python version or platform, or the company index is not configured
  (`--index-url` or `PIP_INDEX_URL`), or there is no network.
- `SSL: CERTIFICATE_VERIFY_FAILED`: a proxy or company certificate: `PIP_CERT=/path/company-ca.pem` (and
  `REQUESTS_CA_BUNDLE` for code that uses requests), rather than `--trusted-host`.
- `python: not found` (exit code 127): the agent only has `python3`.
- Test results: `pytest --junitxml=reports/junit.xml`, then `junit 'reports/*.xml'`. pytest exit code 1 = tests
  failed, 5 = no tests were collected.
- Poetry: `poetry install --no-interaction`; `pyproject.toml changed significantly since poetry.lock was last
  generated`: run `poetry lock` and commit the lock file.
