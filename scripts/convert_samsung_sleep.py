"""Convert the observed Samsung Health CSV export schema to Pocket Botwin sleep JSONL.

Personal inputs/outputs stay outside Git. The caller must explicitly select UTC
export timestamps. This converter never reads the phone or runs ring commands.
Stage codes: Samsung HealthConstants.SleepStage official API (40001..40004).
"""
import argparse
import collections
import csv
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re

STAGES = {'40001': 'AWAKE', '40002': 'LIGHT', '40003': 'DEEP', '40004': 'REM'}


def rows(path):
    with path.open(encoding='utf-8-sig', newline='') as f:
        metadata = next(csv.reader(f))
        result = list(csv.DictReader(f))
    for row in result:
        extra = row.pop(None, [])
        if any(extra):
            raise ValueError('Unexpected extra CSV columns')
    return metadata, result


def utc_ms(value):
    return int(datetime.strptime(value, '%Y-%m-%d %H:%M:%S.%f').replace(tzinfo=timezone.utc).timestamp() * 1000)


def offset_seconds(value):
    match = re.fullmatch(r'UTC([+-])(\d{2})(\d{2})', value)
    if not match:
        raise ValueError('Unsupported offset: ' + value)
    hours, minutes = map(int, match.groups()[1:])
    if hours > 18 or minutes > 59 or (hours == 18 and minutes):
        raise ValueError('Invalid offset')
    return (hours * 3600 + minutes * 60) * (1 if match[1] == '+' else -1)


def convert(root, model):
    def one(pattern):
        paths = list(root.glob(pattern))
        if len(paths) != 1:
            raise ValueError('Expected one file: ' + pattern)
        return paths[0]
    profile_path = one('com.samsung.health.device_profile.*.csv')
    sleep_path = one('com.samsung.shealth.sleep.*.csv')
    stage_path = one('com.samsung.health.sleep_stage.*.csv')
    _, profiles = rows(profile_path)
    metadata, sessions = rows(sleep_path)
    _, stages = rows(stage_path)
    devices = {p['deviceuuid']: p for p in profiles if p['model'] == model}
    if not devices:
        raise ValueError('No matching device model in export')
    by_sleep = collections.defaultdict(list)
    for stage in stages:
        by_sleep[stage['sleep_id']].append(stage)
    prefix = 'com.samsung.health.sleep.'
    output, rejected = [], []
    for row in sessions:
        device = row[prefix + 'deviceuuid']
        if device not in devices:
            continue
        source_id = row[prefix + 'datauuid']
        try:
            start, end = utc_ms(row[prefix + 'start_time']), utc_ms(row[prefix + 'end_time'])
            if not 0 < end - start <= 48 * 3600000:
                raise ValueError('Invalid session duration')
            normalized = sorted({(utc_ms(s['start_time']), utc_ms(s['end_time']), STAGES.get(s['stage'], 'UNKNOWN')) for s in by_sleep[source_id]})
            previous = start
            for a, b, stage in normalized:
                if a < previous or b <= a or b > end:
                    raise ValueError('Overlapping or out-of-session stages')
                previous = b
            coverage = sum(b-a for a,b,stage in normalized if stage != 'UNKNOWN')
            sleep = sum(b-a for a,b,stage in normalized if stage in ('LIGHT','DEEP','REM')) if coverage == end-start else None
            # Original session and linked stage rows remain available for reprocessing.
            raw = json.dumps({'session': row, 'stages': by_sleep[source_id]}, separators=(',', ':')).encode().hex()
            record = dict(source='SAMSUNG_EXPORT',sourceId=source_id,device=model + ':' + device,
                          start=start,end=end,offsetSeconds=offset_seconds(row[prefix+'time_offset']),
                          sleepMillis=sleep,stages=[dict(start=a,end=b,stage=s) for a,b,s in normalized],
                          stageAlgorithm='Samsung exported stages; app '+metadata[1],
                          complete=False,decoderVersion='samsung-csv-v1-utc',rawHex=raw)
            if len(raw) > 2*1024*1024:
                raise ValueError('Record raw preservation exceeds app limit')
            output.append(dict(format='pocketbotwin-sleep',version=1,record=record))
        except (ValueError, KeyError) as error:
            rejected.append(dict(source_id=source_id,reason=str(error)))
    output.sort(key=lambda x: (x['record']['end'],x['record']['sourceId']))
    return output, dict(input_sessions=len(sessions),matched_devices=len(devices),converted=len(output),
                       rejected=rejected,stage_rows=len(stages),timestamp_basis='UTC',
                       source_sha256={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in [profile_path,sleep_path,stage_path]},
                       limits=['Imported reference history, not independent acquisition',
                               'sleep_duration field is not used as asleep time',
                               'Stage-derived sleep duration supplied only with full known stage coverage',
                               'Combined records excluded to avoid double-counting source sessions'])


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--input',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--device-model',required=True)
    parser.add_argument('--timestamp-basis',choices=['utc'],required=True)
    args=parser.parse_args()
    records,report=convert(args.input,args.device_model)
    data=''.join(json.dumps(r,separators=(',',':'))+'\n' for r in records)
    if len(data.encode()) > 20*1024*1024:
        raise ValueError('Output exceeds app import limit; split the date range before importing')
    with args.output.open('x',encoding='utf8',newline='\n') as f:f.write(data)
    with args.output.with_suffix('.report.json').open('x',encoding='utf8') as f:json.dump(report,f,indent=2)
    print(json.dumps({k:v for k,v in report.items() if k not in ['source_sha256','rejected']},indent=2))
    print('Rejected records:',len(report['rejected']))

if __name__=='__main__':main()
