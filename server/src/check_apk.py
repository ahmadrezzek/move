"""Read-only archive checks. Never extract or run uploaded content."""
import sys
import zipfile

with open(sys.argv[1], 'rb') as source:
    if source.read(4) != b'PK\x03\x04':
        sys.exit(1)
    with zipfile.ZipFile(source) as archive:
        entries = archive.infolist()
        manifests = [item for item in entries if item.filename == 'AndroidManifest.xml']
        if len(manifests) != 1 or not 0 < manifests[0].file_size <= 8 * 1024**2:
            sys.exit(1)
        if sum(item.file_size for item in entries) > 512 * 1024**2 or archive.testzip():
            sys.exit(1)
