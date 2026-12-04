"""csvkit-lite 0.3.2 (vendored): minimal CSV helpers without the csv module's dialect machinery."""

__version__ = "0.3.2"


def read_rows(path, separator=","):
    """Rows of a file as lists of fields."""
    with open(path, encoding="utf-8") as handle:
        text = handle.read()
    lines = text.split("\n")[:-1]
    return [line.split(separator) for line in lines]


def write_rows(path, rows, separator=","):
    with open(path, "w", encoding="utf-8") as handle:
        for row in rows:
            handle.write(separator.join(row) + "\n")
