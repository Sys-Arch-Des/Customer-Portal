import os
import re
from pathlib import Path

import psycopg


def database():
    url = os.environ["PMS_DATABASE_URL"].removeprefix("jdbc:")
    return psycopg.connect(
        url,
        user=os.environ["PMS_DATABASE_USER"],
        password=Path(os.environ["PMS_DATABASE_PASSWORD_FILE"]).read_text().strip(),
        connect_timeout=4,
        autocommit=True,
        options="-c statement_timeout=5000",
    )


def kafka_config(path=None):
    lines = Path(path or os.environ["PMS_KAFKA_CONFIG"]).read_text().splitlines()
    props = dict(line.split("=", 1) for line in lines if "=" in line)
    jaas = props["sasl.jaas.config"]
    return {
        "bootstrap.servers": props["bootstrap.servers"],
        "security.protocol": "SASL_SSL",
        "sasl.mechanism": "SCRAM-SHA-512",
        "sasl.username": re.search(r'username="([^"]+)"', jaas)[1],
        "sasl.password": re.search(r'password="([^"]+)"', jaas)[1],
        "ssl.ca.location": props["ssl.truststore.location"],
        "ssl.endpoint.identification.algorithm": "https",
        "allow.auto.create.topics": False,
    }
