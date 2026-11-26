"""Build a private local model/reference pack from the owner's Health APK and export.

Never commit the output. The app validates pinned model hashes and retains export provenance.
"""
import argparse, csv, datetime as dt, json, pathlib, zipfile

def main():
    p=argparse.ArgumentParser()
    p.add_argument('--export',type=pathlib.Path,required=True)
    p.add_argument('--apk',type=pathlib.Path,required=True)
    p.add_argument('--output',type=pathlib.Path,required=True)
    a=p.parse_args()
    if a.output.exists():raise ValueError('Output already exists')
    def read(pattern):
        with next(a.export.glob(pattern)).open(encoding='utf-8-sig') as f:
            next(f);return list(csv.DictReader(f))
    prefix='com.samsung.health.sleep.'
    sessions={r[prefix+'datauuid']:r for r in read('com.samsung.shealth.sleep.2*.csv')}
    stamp=lambda s:int(dt.datetime.strptime(s,'%Y-%m-%d %H:%M:%S.%f').replace(tzinfo=dt.timezone.utc).timestamp()*1000)
    records=[]
    for r in read('com.samsung.shealth.sleep_raw_data.*.csv'):
        s=sessions[r['sleep_uuid']]
        # Export timestamps are UTC; preserve source offset independently.
        offset=s[prefix+'time_offset'].removeprefix('UTC').replace(':','')
        sign=-1 if offset.startswith('-') else 1
        offset_seconds=sign*(int(offset[1:3])*3600+int(offset[3:5])*60)
        common={'id':r['sleep_uuid'],'source':'SAMSUNG_EXPORT','device':s[prefix+'deviceuuid']}
        records.append(dict(common,kind='summary',start=stamp(s[prefix+'start_time']),end=stamp(s[prefix+'end_time']),offset=offset_seconds,bedDelay=int(s['bedtime_detection_delay'] or 0),wakeDelay=int(s['wakeup_time_detection_delay'] or 0)))
        path=(a.export/r['data']).resolve()
        if not path.is_relative_to(a.export.resolve()):raise ValueError('Raw path outside export')
        raw=json.loads(path.read_text())
        records.append(dict(common,kind='raw',version=raw['version'],bins=raw['data']))
    with zipfile.ZipFile(a.apk) as apk,zipfile.ZipFile(a.output,'x',zipfile.ZIP_DEFLATED) as out:
        for name in ['tcn_ibi_t2v_stages_sum_214_l8_db6.tflite','quantiles_db6_vertical.txt']:
            out.writestr(name,apk.read('assets/'+name))
        out.writestr('records.jsonl','\n'.join(json.dumps(r,separators=(',',':')) for r in records)+'\n')
    print(json.dumps({'components':len(records),'output':str(a.output)}))
if __name__=='__main__':main()
