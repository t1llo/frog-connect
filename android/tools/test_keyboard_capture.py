"""Tests for keyboard_capture's scene selection. Runs without a device, adb or Pillow:
python3 -m unittest discover -s android/tools -p 'test_*.py'"""
import os, sys, types, unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
if 'PIL' not in sys.modules:
    try:
        import PIL  # noqa: F401
    except ImportError:  # pair() is never called here; stub Pillow so the module imports
        pil = types.ModuleType('PIL')
        pil.Image = pil.ImageDraw = types.ModuleType('PIL.stub')
        sys.modules['PIL'] = pil
import keyboard_capture as K


class UnknownScenesTest(unittest.TestCase):
    def test_known_scenes_pass(self):
        names = {n for n, _, _ in K.SCENES}
        self.assertEqual(K.unknown_scenes(names, 'input'), [])
        self.assertEqual(K.unknown_scenes(set(), 'input'), [])

    def test_uinput_only_scenes_need_the_flag(self):
        self.assertEqual(K.unknown_scenes({'rec_rollover'}, 'input'), ['rec_rollover needs --touch uinput'])
        for n, _, _ in K.UINPUT_ONLY_SCENES:
            self.assertEqual(K.unknown_scenes({n}, 'uinput'), [])

    def test_typo_is_reported(self):
        self.assertEqual(K.unknown_scenes({'rec_glid', 'rec_glide'}, 'uinput'), ['unknown scene rec_glid'])

    def test_main_exits_non_zero_before_touching_the_device(self):
        argv = ['keyboard_capture.py', '/nonexistent/out', '--scenes', 'rec_rollover']
        with mock.patch.object(sys, 'argv', argv), mock.patch.object(K, 'Dev') as dev, \
                mock.patch('sys.stderr'), self.assertRaises(SystemExit) as cm:
            K.main()
        self.assertNotEqual(cm.exception.code, 0)
        dev.assert_not_called()


if __name__ == '__main__':
    unittest.main()
