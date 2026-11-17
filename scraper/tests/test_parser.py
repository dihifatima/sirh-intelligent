from scraper.parser import parse_profile

HTML = """
<div class="profile">
  <h1 class="name">Sara Alami</h1>
  <p class="title">Développeuse Frontend</p>
  <ul class="skills"><li>React</li><li>TypeScript</li></ul>
</div>
"""


def test_parse_profile():
    profile = parse_profile(HTML)
    assert profile["name"] == "Sara Alami"
    assert profile["title"] == "Développeuse Frontend"
    assert profile["skills"] == ["React", "TypeScript"]


def test_parse_empty_html():
    assert parse_profile("") == {"name": None, "title": None, "skills": []}
