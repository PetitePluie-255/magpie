import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("patch_core", ROOT / "patch_core.py")
patcher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(patcher)

# Integration points from the upstream decoder, including the noteItem/gave
# statements introduced after the old line-context patch was authored.
RESPONSES = '''
\t// web_search_call
\tAction *struct {
\t\tSources []struct {
\t\t\tURL string `json:"url"`
\t\t} `json:"sources"`
\t} `json:"action,omitempty"`
type responsesDecoder struct {
    started bool
    gave bool
}
case "response.output_item.done":
    d.noteItem(ev.Item.Type)
    hits = append(hits, Hit{Title: src.URL, URL: src.URL})
    d.gave = true
    emit(Event{Kind: KSearch, Text: a.Query, Hits: hits})
case "response.completed", "response.incomplete", "response.failed":
    d.endCall(emit)
'''
WHOLE = 'if dropOffsetlessCitations(output) {\n    v["output"] = raw(output)\n}\n'


class PatchCoreTests(unittest.TestCase):
    def write_source(self, directory, responses=RESPONSES):
        folder = Path(directory) / "internal/gateway"
        folder.mkdir(parents=True)
        (folder / "responses.go").write_text(responses)
        (folder / "whole_stream.go").write_text(WHOLE)
        return folder

    def test_new_upstream_statements_survive_integration(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(patcher.subprocess, "run"):
            folder = self.write_source(directory)
            patcher.integrate_search_citations(Path(directory))
            result = (folder / "responses.go").read_text()
            self.assertIn('d.searches.message(ev.Item)\n    d.noteItem(ev.Item.Type)', result)
            self.assertIn('d.gave = true\n    d.searches.search(', result)
            self.assertIn('gave bool', result)
            self.assertIn('carryResponseCitations(output)', (folder / "whole_stream.go").read_text())

    def test_missing_or_ambiguous_anchor_changes_neither_file(self):
        for invalid in [RESPONSES.replace('type responsesDecoder struct {', 'type renamedDecoder struct {'),
                        RESPONSES.replace('// web_search_call', '// renamed search'),
                        RESPONSES + '\n} `json:"action,omitempty"`\n',
                        RESPONSES + '\nemit(Event{Kind: KSearch, Text: a.Query, Hits: hits})\n']:
            with self.subTest(source=invalid), tempfile.TemporaryDirectory() as directory, patch.object(patcher.subprocess, "run") as command:
                folder = self.write_source(directory, invalid)
                with self.assertRaises(ValueError):
                    patcher.integrate_search_citations(Path(directory))
                self.assertEqual((folder / "responses.go").read_text(), invalid)
                self.assertEqual((folder / "whole_stream.go").read_text(), WHOLE)
                command.assert_not_called()
