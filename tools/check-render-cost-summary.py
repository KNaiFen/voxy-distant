"""Regression for the real Photon second pair and diagnostic-only noise."""
import importlib.util
from pathlib import Path

spec = importlib.util.spec_from_file_location('render_cost_summary', Path(__file__).with_name('render-cost-summary.py'))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
windows = {label: {'fullGpu': {'0.5': value}} for label, value in
           [('A1', 3.551232), ('B1', 3.639296), ('B2', 3.632128), ('A2', 3.566592)]}
result = module.pair_metric(windows, 'fullGpu', '0.5', ('A1', 'B1', 'B2', 'A2'), [], [('A1', 'A2')], .10)
assert abs(result['baseline'] - 3.558912) < 1e-12
assert abs(result['B'][0]['interval'][1] - .095744) < 1e-12
assert result['B'][0]['verdict'] == 'PASS'
windows = {label: {'cpuWallMillis': {'0.95': value}} for label, value in
           [('A1', 1.0), ('B1', 1.0), ('B2', 1.01), ('A2', 1.06)]}
result = module.pair_metric(windows, 'cpuWallMillis', '0.95', ('A1', 'B1', 'B2', 'A2'), [], [('A1', 'A2')], .10)
assert result['noise'] and all(b['verdict'] == 'PASS' for b in result['B'])
print('PASS: Photon second-pair mean, 0.095744ms upper bound, noisy valid intervals')
