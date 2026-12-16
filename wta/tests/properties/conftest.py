def pytest_configure(config):
    config.addinivalue_line("markers", "baseline: the slow MRC-28 property baseline (runs only with WTA_PBT set)")
