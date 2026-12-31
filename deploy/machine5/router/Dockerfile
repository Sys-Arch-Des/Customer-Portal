FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
WORKDIR /app
COPY requirements.txt .
RUN pip install --disable-pip-version-check --no-cache-dir --only-binary=:all: -r requirements.txt
COPY *.py ./
USER 10001:10001
HEALTHCHECK --interval=10s --timeout=4s --start-period=25s --retries=3 CMD ["python","-c","import time,os;assert time.time()-os.stat('/tmp/ready').st_mtime < 20"]
CMD ["python","main.py"]
