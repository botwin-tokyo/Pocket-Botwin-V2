import importlib.util
from pathlib import Path
import unittest

spec=importlib.util.spec_from_file_location('sleep_converter',Path(__file__).parents[1]/'convert_samsung_sleep.py')
converter=importlib.util.module_from_spec(spec)
spec.loader.exec_module(converter)

class SleepConversionTest(unittest.TestCase):
    def test_utc_timestamp_is_not_shifted_twice(self):
        self.assertEqual(0,converter.utc_ms('1970-01-01 00:00:00.000'))
        self.assertEqual(-14400,converter.offset_seconds('UTC-0400'))
        self.assertEqual(20700,converter.offset_seconds('UTC+0545'))
    def test_offsets_and_timestamp_fail_closed(self):
        for text in ['local','UTC+1860','UTC-1900','UTC+0100junk']:
            with self.assertRaises(ValueError):converter.offset_seconds(text)
        with self.assertRaises(ValueError):converter.utc_ms('yesterday')

if __name__=='__main__':unittest.main()
