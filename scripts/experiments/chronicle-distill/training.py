"""Disjoint synthetic adaptation data, not a source of held-out evaluation examples."""

import argparse
from corpus import compact, examples, pilot


# A state change, a non-event, a trigger, and an independent follow-up task.
DOMAINS = [
    ("image resizer", "width", "768 px", "512 px", "portrait photos", "map the canal locks"),
    ("courier planner", "radius", "8 km", "5 km", "late pickups", "repair the math quiz"),
    ("catalogue printer", "font", "Grove", "Linden", "folded inserts", "estimate a battery lifetime"),
    ("solar monitor", "gain", "12 dB", "9 dB", "cloudy days", "explain the book binding"),
    ("greenhouse", "humidity", "69%", "52%", "wet mornings", "find the lost invoice"),
    ("snow forecast", "grid", "3 km", "7 km", "coastal stations", "summarize the film schedule"),
    ("music player", "volume", "42", "39", "wired headphones", "locate the census tables"),
    ("chart renderer", "palette", "moss", "cobalt", "high contrast mode", "measure the postage rate"),
    ("tile kiln", "temperature", "980 C", "940 C", "red clay", "trace a network reset"),
    ("route finder", "penalty", "72", "18", "steep slopes", "sort the fabric swatches"),
    ("movie encoder", "frame rate", "25 fps", "24 fps", "web previews", "draft a hiking guide"),
    ("weather balloon", "altitude", "7 km", "11 km", "trial flights", "review an expense form"),
    ("print queue", "priority", "8", "2", "brochures", "explain how the ferry runs"),
    ("seed sorter", "mesh", "4 mm", "6 mm", "winter wheat", "trace the calendar import"),
    ("room booking app", "cutoff", "14:00", "17:00", "weekends", "map the dye supply chain"),
    ("vibration logger", "period", "62 ms", "95 ms", "slow mode", "compare two bicycle frames"),
]


def training():
    for i, (device, field, chosen, rejected, condition, other) in enumerate(DOMAINS):
        query = f"What {field} does the {device} use for {condition}?"
        decision = f"For {condition} the {device} uses {chosen}, not {rejected}."
        idle = f"Automatic terminal notice: pane {i+2} reattached, viewport {88+i}x36."
        check = f"Inspect the {field} of the {device} on {condition}."
        proposals = f"{chosen} was proposed. The owner declined it. {rejected} is still in effect."
        yield "idle", f"s-{idle}|d-Tools loaded: open, search, zoom.|t-Ready; client {i+1} connected."
        yield "fact", f"d+{decision}|a=This value is unchanged from the last release."
        yield "commitment", f"u+{query}|a={proposals}|u=Do not change it yet."
        yield "separate", f"s-{idle}|d+{check}|t={decision}|u+New topic: {other}."
        yield "return", f"u+{check}|d+Unrelated, {other}.|s-{idle}|u+Back to the {device}: {query}"
        yield "interrupted", f"d+{check}|s-{idle}|t=No measurement for {condition}.|a=The value remains unknown."
        yield "internal", f"d-{idle}|.+Request: {check}|.-[Client disconnected]"
        yield "mixed", f"u+{query}|a={decision}|.-[end of terminal recording]|.=Do not generalize beyond {condition}."
        yield "prior", f"p{check}|t={decision}|d-{idle}|a=No files changed."
        yield "replace", f"p{check}|s-{idle}|u+Completely separate request: {other}."


def cases():
    rows = list(examples(training()))
    if {r['key'] for r in rows}.intersection(r['key'] for r in examples(pilot())):
        raise ValueError("window shared with evaluation")
    return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--requests", action="store_true")
    args = parser.parse_args()
    for example in cases():
        if args.requests:
            example = {k: example[k] for k in ("key", "system", "payload")}
        print(compact(example))
