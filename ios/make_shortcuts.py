#!/usr/bin/env python3
"""Build the two iPhone shortcuts from source, so you can read what they do before you install them.

  python3 ios/make_shortcuts.py OUT_DIR          write unsigned files
  python3 ios/make_shortcuts.py --show FILE      print the steps inside a signed file (needs: pip install pyliblzfse)

Each shortcut has one step: send {app, sender, text} to the link you paste when you add it. It talks to no other host.
iOS only opens signed files. On a Mac:  shortcuts sign --mode anyone --input IN --output OUT
"""
import json, plistlib, re, sys, uuid
from pathlib import Path

OBJECT = "\ufffc"  # where Shortcuts puts a variable inside a text


def text(value):
    """Plain text, or one variable that iOS fills in at run time."""
    if isinstance(value, str): return {"Value": {"string": value}, "WFSerializationType": "WFTextTokenString"}
    return {"Value": {"string": OBJECT, "attachmentsByRange": {"{0, 1}": value}}, "WFSerializationType": "WFTextTokenString"}


def field(name): return {"Type": "WFPropertyVariableAggrandizement", "PropertyName": name}
def message(*fields): return {"Type": "ExtensionInput", **({"Aggrandizements": [*fields]} if fields else {})}
def notification(*fields): return {"Type": "TriggerOutput", "TriggerIdentifier": "WFNotificationTrigger", "Aggrandizements": [*fields]}


def shortcut(name, note, body, trigger, inputs, color, glyph):
    fixed = lambda part: str(uuid.uuid5(uuid.NAMESPACE_URL, f"pingthrough/{name}/{part}")).upper()
    send = {"UUID": fixed("send"), "WFHTTPMethod": "POST", "WFHTTPBodyType": "JSON", "WFJSONValues": {
        "WFSerializationType": "WFDictionaryFieldValue",
        "Value": {"WFDictionaryFieldValueItems": [{"WFItemType": 0, "WFKey": text(k), "WFValue": text(v)} for k, v in body.items()]}}}
    return {
        "WFWorkflowClientVersion": "5113.0.1.1.1", "WFWorkflowMinimumClientVersion": 900, "WFWorkflowMinimumClientVersionString": "900",
        "WFWorkflowIcon": {"WFWorkflowIconStartColor": color, "WFWorkflowIconGlyphNumber": glyph},
        "WFWorkflowTypes": [], "WFQuickActionSurfaces": [], "WFWorkflowOutputContentItemClasses": [],
        "WFWorkflowInputContentItemClasses": inputs, "WFWorkflowHasShortcutInputVariables": bool(inputs), "WFWorkflowHasOutputFallback": False,
        "WFWorkflowImportQuestions": [{"ParameterKey": "WFURL", "Category": "Parameter", "ActionIndex": 1, "Text": "Paste your pingthrough link"}],
        "WFWorkflowActions": [
            {"WFWorkflowActionIdentifier": "is.workflow.actions.comment", "WFWorkflowActionParameters": {"WFCommentActionText": note}},
            {"WFWorkflowActionIdentifier": "is.workflow.actions.downloadurl", "WFWorkflowActionParameters": send}],
        "WFWorkflowTriggers": [{"WFTriggerUUID": fixed("trigger"), **trigger}]}


SHORTCUTS = {
    "Pingthrough codes": shortcut(
        "codes", "Sends each new text message to your own server. The server keeps sign-in codes only, unless you told it to keep all.\n\n"
        "Turn on Automation in the trigger above. github.com/wicolian/pingthrough",
        {"app": "Messages", "sender": message(field("Sender")), "text": message()},
        {"WFTriggerIdentifier": "WFMessageTrigger", "WFTriggerSerializedParameters": {"WFMessageConditions": {
            "WFSerializationType": "WFContentPredicateTableTemplate", "Value": {
                "WFActionParameterFilterPrefix": 1, "WFContentPredicateBoundedDate": False,
                "WFActionParameterFilterTemplates": [{"Operator": 1, "Property": "Message", "Removable": False, "Values": {"Text": " "}}]}}}},
        ["WFStringContentItem", "WFContactContentItem", "WFGenericFileContentItem", "WFRichTextContentItem"], 463140863, 61440),
    "Pingthrough alerts": shortcut(
        "alerts", "Sends each notification from the apps you pick to your own server. Needs iOS 27.\n\n"
        "Pick the apps and turn on Automation in the trigger above. github.com/wicolian/pingthrough",
        {"app": notification(field("App")), "app_id": notification(field("App"), field("Bundle Identifier")), "sender": notification(field("Title")),
         "subtitle": notification(field("Subtitle")), "text": notification(field("Body"))},
        {"WFTriggerIdentifier": "WFNotificationTrigger", "WFTriggerSerializedParameters": {"SelectedApps": []}},
        [], 4274264319, 59511),
}


def show(path):
    import liblzfse
    raw = Path(path).read_bytes()
    if raw[:4] != b"AEA1": data = raw
    else:
        data = liblzfse.decompress(raw[raw.index(b"bvx"):]); data = data[data.index(b"bplist00"):]
    p = plistlib.loads(data)
    print(json.dumps({k: p.get(k) for k in ("WFWorkflowActions", "WFWorkflowTriggers", "WFWorkflowImportQuestions")}, indent=1, ensure_ascii=False))


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--show": show(sys.argv[2])
    elif len(sys.argv) == 2 and not sys.argv[1].startswith("-"):
        out = Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
        for name, plist in SHORTCUTS.items(): (out / f"{name}.shortcut").write_bytes(plistlib.dumps(plist, fmt=plistlib.FMT_BINARY))
        print("\n".join(sorted(str(p) for p in out.glob("*.shortcut"))))
    else: sys.exit(__doc__)
