"""Chat channels, and the voice state other participants announce."""
import unittest
from unittest.mock import patch

from agora_canvas import CanvasSession


class ChatTest(unittest.TestCase):
    def setUp(self):
        self.canvas = CanvasSession(None, 42, timeout=10)
        self.addCleanup(self.canvas.close)
        self.canvas._presence._handle(dict(type='rtc_peers', self_peer_id='me',
                                           peers=[dict(peer_id='other')]))

    def test_channels_chat_and_who_is_in_a_call(self):
        self.canvas._items = {'a': dict(kind='channel', channelType='text'),
                              'b': dict(kind='channel', channelType='voice'),
                              'c': dict(kind='channel', channelType='category')}
        self.assertEqual(set(self.canvas.channels), {'a', 'b'})
        self.canvas._presence._handle(dict(type='voice_state', peer_id='other',
                                           channel='talk', active=True, muted=True))
        peer = self.canvas.peers[0]
        self.assertEqual(peer['voice_channel'], 'talk')
        self.assertTrue(peer['voice_muted'])
        with self.assertRaises(ValueError):
            self.canvas.send_chat('가' * 1400)
        with patch.object(self.canvas, '_request') as request:
            self.canvas.chat_history('text1', before=6)
            request.assert_called_once_with(dict(type='chat_history', room_id='general',
                                                 object_id='text1', to_sequence=5, limit=50))
            self.canvas.send_chat('hello')
            request.assert_called_with(dict(type='chat', room_id='general', text='hello'))


if __name__ == '__main__':
    unittest.main()
