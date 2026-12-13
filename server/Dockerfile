FROM python:3.11-slim

WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY main.py keygen.py ./

ENV DB_PATH=/data/sponsor.db
ENV PRIVATE_KEY_PATH=/data/ecdsa_private.pem

VOLUME ["/data"]
EXPOSE 8787

CMD ["uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8787"]
