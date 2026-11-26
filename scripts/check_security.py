#!/usr/bin/env python3
from pathlib import Path
import re,sys
root=Path(__file__).resolve().parents[1]; errors=[]
patterns=[r'sk-[A-Za-z0-9]{24,}',r'gh[pousr]_[A-Za-z0-9]{30,}',r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----',r'AIza[A-Za-z0-9_-]{30,}']
for p in root.rglob('*'):
 if not p.is_file() or any(x in p.parts for x in ['.git','.gradle','build','.kotlin']):continue
 if p.suffix in ['.jks','.keystore']:errors.append(str(p))
 if p.suffix not in ['.kt','.kts','.xml','.json','.md','.toml','.yml','.properties']:continue
 s=p.read_text(errors='replace')
 if any(re.search(x,s) for x in patterns):errors.append(str(p))
 if p.suffix=='.kt' and ('fallbackToDestructiveMigration(' in s or 'X509TrustManager' in s):errors.append('unsafe storage/TLS pattern: '+str(p))
print('PASS: source credential / unsafe fallback scan' if not errors else '\n'.join(errors));sys.exit(bool(errors))
