/** Presentation grouping only: matching continues to use the existing flat skill list. */
export function skillGroups(skills: string[]) {
  const groups: Record<string, string[]> = {
    Langages: [],
    Frameworks: [],
    Outils: [],
    "Compétences fonctionnelles": [],
    Technologies: [],
  };
  for (const skill of skills) {
    const key =
      /^(Python|Java|JavaScript|TypeScript|SQL|C\+\+|C#|R|PHP|Dart|Kotlin|Swift|Bash|MATLAB|HTML|CSS)$/i.test(
        skill,
      )
        ? "Langages"
        : /^(React(?: Native)?|Next.js|Vue.js|Angular|Django|Flask|FastAPI|Laravel|Symfony|Spring(?: Boot)?|Flutter|Express|TensorFlow|PyTorch|Bootstrap|Tailwind CSS|.NET|ASP.NET)$/i.test(
              skill,
            )
          ? "Frameworks"
          : /^(Git|GitHub|GitLab|Docker|Jira|Figma|Excel|Power BI|Tableau|Jenkins|Terraform|Ansible|dbt)$/i.test(
                skill,
              )
            ? "Outils"
            : /^(Agile|Scrum|UX|UI|Design System|Machine Learning|Cybersécurité)$/i.test(
                  skill,
                )
              ? "Compétences fonctionnelles"
              : "Technologies";
    if (!groups[key].includes(skill)) groups[key].push(skill);
  }
  return Object.entries(groups).filter(([, values]) => values.length);
}
