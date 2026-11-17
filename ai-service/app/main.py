from fastapi import FastAPI
from pydantic import BaseModel

app = FastAPI(title="SIRH AI Service")


class MatchRequest(BaseModel):
    required_skills: list[str]
    candidate_skills: list[str]


def compute_score(required: list[str], candidate: list[str]) -> float:
    """Score simple : part des compétences demandées que le candidat possède."""
    if not required:
        return 0.0
    req = {s.lower() for s in required}
    cand = {s.lower() for s in candidate}
    return round(len(req & cand) / len(req), 2)


@app.get("/health")
def health():
    return {"status": "UP", "service": "ai-service"}


@app.post("/match")
def match(body: MatchRequest):
    return {"score": compute_score(body.required_skills, body.candidate_skills)}
