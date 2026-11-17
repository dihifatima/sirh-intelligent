FROM python:3.11-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY scraper ./scraper
# Placeholder : sera remplacé par le vrai point d'entrée du scraper
CMD ["python", "-c", "from scraper.parser import parse_profile; print('scraper OK')"]
