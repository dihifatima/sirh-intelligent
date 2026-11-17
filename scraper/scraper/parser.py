from bs4 import BeautifulSoup


def parse_profile(html: str) -> dict:
    """Extrait nom, titre et compétences d'une page de profil (HTML simplifié)."""
    soup = BeautifulSoup(html, "html.parser")
    name = soup.select_one(".name")
    title = soup.select_one(".title")
    return {
        "name": name.get_text(strip=True) if name else None,
        "title": title.get_text(strip=True) if title else None,
        "skills": [li.get_text(strip=True) for li in soup.select(".skills li")],
    }
