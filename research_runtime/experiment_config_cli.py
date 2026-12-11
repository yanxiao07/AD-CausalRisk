"""Exchange approved experiment metadata as files without starting a research run."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import sys

from .experiment_config import (
    MAX_BYTES, ExperimentConfigError, _constant, _unique_pairs,
    export_experiment_config, load_experiment_config,
)


def read_bounded(path):
    with path.open('rb') as stream:
        return stream.read(MAX_BYTES + 1)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    export = commands.add_parser('export', help='Create a metadata package from an explicit selection')
    export.add_argument('selection', type=Path)
    export.add_argument('output', type=Path)
    verify = commands.add_parser('verify', help='Check a package against a separately retained digest')
    verify.add_argument('package', type=Path)
    verify.add_argument('--sha256', required=True)
    args = parser.parse_args()
    try:
        if args.command == 'export':
            selection = read_bounded(args.selection)
            if not 1 <= len(selection) <= MAX_BYTES:
                raise ExperimentConfigError('CONFIG_BYTES')
            selected = json.loads(selection.decode('utf-8'), object_pairs_hook=_unique_pairs,
                                  parse_constant=_constant)
            raw = export_experiment_config(selected)
            checksum = sha256(raw).hexdigest()
            package = load_experiment_config(raw, expected_sha256=checksum)
            with args.output.open('xb') as output:
                output.write(raw)
        else:
            checksum = args.sha256
            package = load_experiment_config(read_bounded(args.package), expected_sha256=checksum)
    except ExperimentConfigError as error:
        print(json.dumps({'status': 'REJECTED', 'errorCode': str(error)}), file=sys.stderr)
        return 1
    except (UnicodeError, ValueError, RecursionError):
        print('{"status":"REJECTED","errorCode":"CONFIG_JSON"}', file=sys.stderr)
        return 1
    except OSError:
        print('{"status":"REJECTED","errorCode":"CONFIG_FILE"}', file=sys.stderr)
        return 1

    print(json.dumps({'status': 'EXPORTED' if args.command == 'export' else 'VERIFIED',
                      'sha256': checksum, 'schemaVersion': package['schemaVersion'],
                      'executionAuthorized': False, 'clinicalUse': False}))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
