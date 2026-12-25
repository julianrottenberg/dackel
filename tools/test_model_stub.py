#!/usr/bin/env python3
"""Which of its fixed replies the model stub picks."""
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).parent / "test-nod"))
import model_stub


def tool(name):
    return {"type": "function", "function": {"name": name}}


CALL = {"role": "assistant", "tool_calls": [{"id": "1", "type": "function", "function": {"name": "save", "arguments": "{}"}}]}
DONE = {"role": "assistant", "content": "Done."}
OWNER = {"role": "user", "content": [{"type": "text", "text": "marker-1"}]}


class ReplyTest(unittest.TestCase):
    def setUp(self):
        model_stub.REPLIES[:] = [{"match": "marker-1", "reply": CALL}, {"match": "marker", "reply": DONE}]

    def reply(self, *messages, tools=("save",)):
        return model_stub.reply_for({"messages": list(messages), "tools": [tool(name) for name in tools]})

    def test_owner_text_before_a_message_of_nod(self):
        self.assertIs(self.reply(OWNER, {"role": "user", "content": "memory index"}), CALL)

    def test_nothing_before_the_last_answer_counts(self):
        self.assertIsNone(self.reply(OWNER, CALL, {"role": "tool", "content": "saved"}))

    def test_instructions_do_not_count(self):
        for role in ("system", "developer"):
            self.assertIsNone(self.reply({"role": role, "content": "marker-1"}, {"role": "user", "content": "hello"}))

    def test_a_tool_that_is_not_offered_is_not_called(self):
        self.assertIs(self.reply(OWNER, tools=()), DONE)


if __name__ == "__main__":
    unittest.main()
