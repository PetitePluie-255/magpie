"""Integrate the search overlay at explicit Go declarations and decoder cases."""
from pathlib import Path
import subprocess


def replace_once(text, old, new, label):
    count = text.count(old)
    if count != 1:
        raise ValueError(f"Upstream integration point {label}: expected one match, found {count}")
    return text.replace(old, new, 1)


def integrate_search_citations(source: Path):
    responses = source / "internal/gateway/responses.go"
    whole = source / "internal/gateway/whole_stream.go"
    text = responses.read_text()
    start_marker = "\t// web_search_call\n"
    end_marker = '} `json:"action,omitempty"`'
    if text.count(start_marker) != 1 or text.count(end_marker) != 1:
        raise ValueError("Upstream search action declaration must match exactly once")
    start = text.index(start_marker)
    end = text.index(end_marker, start)
    action = text[start:end]
    extended = replace_once(
        action, 'URL string `json:"url"`',
        'URL string `json:"url"`\nTitle string `json:"title"`\n'
        'Summary string `json:"summary"`\nPublishTime string `json:"publish_time"`',
        "search source fields")
    text = text[:start] + extended + text[end:]
    text = replace_once(text, "type responsesDecoder struct {\n",
                        "type responsesDecoder struct {\nsearches responseSearchCitations\n",
                        "decoder state")
    text = replace_once(text, 'case "response.output_item.done":\n',
                        'case "response.output_item.done":\nd.searches.message(ev.Item)\n',
                        "completed item")
    text = replace_once(text, "Hit{Title: src.URL, URL: src.URL}",
                        "Hit{Title: cmp.Or(src.Title, src.URL), URL: src.URL, Cited: src.Summary, PageAge: src.PublishTime}",
                        "search source metadata")
    text = replace_once(text, "emit(Event{Kind: KSearch, Text: a.Query, Hits: hits})",
                        "d.searches.search(Event{Kind: KSearch, Text: a.Query, Hits: hits}, emit)",
                        "search delivery")
    text = replace_once(text, 'case "response.completed", "response.incomplete", "response.failed":\n',
                        'case "response.completed", "response.incomplete", "response.failed":\n'
                        'd.searches.flush(ev.Response.Output, emit)\n', "terminal citations")
    normalized = replace_once(whole.read_text(), "if dropOffsetlessCitations(output) {",
                              "carryResponseCitations(output)\nif dropOffsetlessCitations(output) {",
                              "whole-response normalization")
    # Check all anchors before writing either source file. Adjacent upstream
    # statements (including noteItem and gave) remain exactly as authored.
    responses.write_text(text)
    whole.write_text(normalized)
    subprocess.run(["gofmt", "-w", str(responses), str(whole)], check=True)
