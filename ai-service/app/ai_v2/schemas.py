from typing import Literal

from pydantic import BaseModel, ConfigDict, Field


class Strict(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, str_strip_whitespace=True)


class Evidence(Strict):
    block_id: int = Field(gt=0)
    quote: str = Field(min_length=1)


class Fact(Strict):
    value: str = Field(min_length=1)
    evidence: list[Evidence] = Field(min_length=1)


class Identity(Strict):
    name: Fact | None


class Location(Strict):
    city: Fact | None
    mobility: Fact | None
    remote: Fact | None


Employment = Literal["internship", "apprenticeship", "full_time", "part_time", "freelance", "contract", "unknown"]
Level = Literal["A1", "A2", "B1", "B2", "C1", "C2", "unspecified"]
Seniority = Literal["junior", "mid", "senior", "lead"]


class Experience(Strict):
    company: str | None
    title: str | None
    employment_type: Employment
    start_date: str | None
    end_date: str | None
    is_current: bool
    description: str | None
    skills: list[str]
    evidence: list[Evidence] = Field(min_length=1)


class Language(Strict):
    name: str
    raw_level: str | None
    evidence: list[Evidence] = Field(min_length=1)


class Education(Strict):
    school: str | None
    degree: str | None
    evidence: list[Evidence] = Field(min_length=1)


class Profile(Strict):
    identity: Identity
    location: Location
    summary: Fact | None
    experiences: list[Experience]
    education: list[Education]
    skills: list[Fact]
    projects: list[Fact]
    languages: list[Language]
    certifications: list[Fact]


class LanguageNeed(Strict):
    name: str = Field(min_length=1)
    level: str | None


class MustHave(Strict):
    min_professional_years: float | None = Field(ge=0, le=60)
    min_internship_years: float | None = Field(ge=0, le=60)
    include_internships: bool
    seniority: Seniority | None
    seniority_operator: Literal["gte", "eq", "lte"] | None
    required_skills: list[str]
    languages: list[LanguageNeed]
    location: str | None


class NiceToHave(Strict):
    skills: list[str]
    languages: list[LanguageNeed]


class QueryDraft(Strict):
    must_have: MustHave
    nice_to_have: NiceToHave
    semantic_intent: str
    needs_clarification: bool
    clarification: str | None


class SearchRequest(Strict):
    query: str = Field(min_length=1, max_length=12000)


class Hypothesis(Strict):
    title: str
    skills: list[str]
    technologies: list[str]
    domain: str
    activities: list[str]


class Hypotheses(Strict):
    profiles: list[Hypothesis] = Field(min_length=2, max_length=3)
