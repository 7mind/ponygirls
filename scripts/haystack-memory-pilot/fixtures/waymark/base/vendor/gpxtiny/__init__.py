"""gpxtiny 0.4.1 (vendored): the track points of a GPX file, with nothing but the standard library."""
from xml.etree import ElementTree

__version__ = "0.4.1"

NAMESPACES = ("{http://www.topografix.com/GPX/1/1}", "{http://www.topografix.com/GPX/1/0}", "")


class GpxError(ValueError):
    pass


def _track(path):
    try:
        root = ElementTree.parse(path).getroot()
    except ElementTree.ParseError as error:
        raise GpxError(f"{path}: {error}") from None
    for namespace in NAMESPACES:
        track = root.find(f"{namespace}trk")
        if track is not None:
            return track, namespace
    raise GpxError(f"{path}: no track")


def read_name(path):
    """The name of the first track, or None."""
    track, namespace = _track(path)
    return track.findtext(f"{namespace}name")


def read_points(path):
    """The points of the first track as (latitude, longitude, elevation in metres)."""
    track, namespace = _track(path)
    segment = track.find(f"{namespace}trkseg")
    if segment is None:
        return []
    points = []
    for point in segment.iter(f"{namespace}trkpt"):
        elevation = point.findtext(f"{namespace}ele")
        if elevation is None:
            raise GpxError(f"{path}: a track point without elevation")
        points.append((float(point.get("lat")), float(point.get("lon")), float(elevation)))
    return points
