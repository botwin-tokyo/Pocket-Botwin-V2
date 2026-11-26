#!/usr/bin/env python3
"""Fail closed on forbidden module edges, feature imports, and dependency cycles."""
from pathlib import Path
import re, sys
root=Path(__file__).resolve().parents[1]
graph={}; errors=[]
for build in root.glob('**/build.gradle.kts'):
 if any(x in build.parts for x in ['build','.gradle']):continue
 name=':'.join(build.relative_to(root).parts[:-1])
 if not name:continue
 deps=re.findall(r'project\(":([\w:]+)"\)',build.read_text())
 graph[name]=deps
 for dep in deps:
  if name.startswith('feature:') and dep.startswith('feature:'):errors.append(f'{name} imports {dep}')
  if name.startswith(('runtime:','adapter:')) and dep.startswith('feature:'):errors.append(f'{name} imports feature {dep}')
  if name in ['core:model','core:contracts'] and dep.startswith(('feature:','runtime:','adapter:','app')):errors.append(f'{name} reverses boundary to {dep}')
  if name.startswith('adapter:') and dep=='core:designsystem':errors.append(f'{name} imports UI')
  if dep=='core:testing' and 'debugImplementation(project(":core:testing"))' not in build.read_text():errors.append(f'fake dependency not debug-only: {name}')
for src in root.glob('**/src/main/**/*.kt'):
 if '/build/' in str(src):continue
 module=':'.join(src.relative_to(root).parts[:src.relative_to(root).parts.index('src')])
 for imp in re.findall(r'^import (\S+)',src.read_text(),re.M):
  if module.startswith('feature:') and imp.startswith('com.pocketbotwin.feature.') and not imp.startswith('com.pocketbotwin.'+module.replace(':','.')+'.'):errors.append(f'{src}: cross-feature import {imp}')
  if module.startswith(('runtime:','adapter:')) and imp.startswith(('androidx.compose','com.pocketbotwin.feature.')):errors.append(f'{src}: UI import {imp}')
def visit(n,chain):
 if n in chain:errors.append('Cycle: '+ ' -> '.join(chain+[n]));return
 for d in graph.get(n,[]):visit(d,chain+[n])
for n in graph:visit(n,[])
print('\n'.join(errors) if errors else f'PASS: {len(graph)} module boundaries, no cycles')
sys.exit(bool(errors))
