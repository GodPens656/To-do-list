"""Export the project's Dropbox configuration for a private client installation."""

import argparse
import json
from pathlib import Path
import runpy


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=Path("diary-config.json"))
    args = parser.parse_args()
    project = Path(__file__).resolve().parent.parent
    fields = runpy.run_path(str(project / "secret.py"))
    config = {
        key: str(fields.get(key) or "")
        for key in ("ENCRYPTION_KEYWORD", "DROPBOX_APP_KEY", "DROPBOX_REFRESH_TOKEN",
                    "DROPBOX_APP_SECRET", "DROPBOX_ACCESS_TOKEN")
    }
    if not config["ENCRYPTION_KEYWORD"] or not (
        config["DROPBOX_ACCESS_TOKEN"]
        or (config["DROPBOX_APP_KEY"] and config["DROPBOX_REFRESH_TOKEN"])
    ):
        parser.exit(1, "В secret.py нужны фраза шифрования и токены Dropbox.\n")
    args.output.resolve().parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("x", encoding="utf-8") as file:
        json.dump(config, file, ensure_ascii=False, indent=2)
    print("Файл конфигурации Dropbox создан.")


if __name__ == "__main__":
    main()
