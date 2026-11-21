import { PDFDocument, StandardFonts } from "pdf-lib";
import { imageOnlyPDF } from "./pdf-fixtures";
export type ReferenceEvent = {
  title: string;
  kind: string;
  organization: string;
  start: string;
  end: string;
  ongoing?: boolean;
};
type Row = { text: string; title?: boolean; heading?: boolean };
export type ReferenceCV = {
  id: string;
  columns?: boolean;
  multipage?: boolean;
  rows: Row[][];
  expected: ReferenceEvent[];
  skills: string[];
  image?: boolean;
};
const row = (text: string, title = false): Row => ({ text, title });
const heading = (text: string): Row => ({ text, heading: true });
export const referenceCVs: ReferenceCV[] = [
  {
    id: "reference-hps",
    columns: true,
    skills: ["Java", "Python", "SQL", "Git", "Docker"],
    rows: [
      [
        heading("F O R M A T I O N"),
        row("Cycle ingénieur informatique", true),
        row("École Atlas"),
        row("2026–2027"),
        row("Licence Informatique", true),
        row("Université Boréale"),
        row("2023 – 2025"),
        row("Baccalauréat scientifique", true),
        row("Lycée Azur"),
        row("2022"),
        heading("CERTIFICATIONS"),
        row("Cloud Fundamentals", true),
        row("Institut Delta"),
        row("2025"),
        row("Data Foundations", true),
        row("Académie Sigma"),
        row("2026"),
        row("Sécurité des systèmes", true),
        row("École Atlas"),
        heading("LANGUES"),
        row("Français, Anglais"),
      ],
      [
        heading("STAGES"),
        row("Stage développement logiciel", true),
        row("HPS"),
        row("Juin – août 2026"),
        row("Développement d'une API Java et SQL."),
        row("• Tests automatisés et documentation technique."),
        heading("PROJETS ACADÉMIQUES"),
        row("Portail mobilité", true),
        row("2025"),
        row("Application Python et SQL."),
        heading("COMPÉTENCES TECHNIQUES"),
        row("Java, Python, SQL, Git, Docker"),
      ],
    ],
    expected: [
      {
        title: "Cycle ingénieur informatique",
        kind: "education",
        organization: "École Atlas",
        start: "2026",
        end: "2027",
      },
      {
        title: "Licence Informatique",
        kind: "education",
        organization: "Université Boréale",
        start: "2023",
        end: "2025",
      },
      {
        title: "Baccalauréat scientifique",
        kind: "education",
        organization: "Lycée Azur",
        start: "2022",
        end: "",
      },
      {
        title: "Cloud Fundamentals",
        kind: "certification",
        organization: "Institut Delta",
        start: "2025",
        end: "",
      },
      {
        title: "Data Foundations",
        kind: "certification",
        organization: "Académie Sigma",
        start: "2026",
        end: "",
      },
      {
        title: "Sécurité des systèmes",
        kind: "certification",
        organization: "École Atlas",
        start: "",
        end: "",
      },
      {
        title: "Stage développement logiciel",
        kind: "internship",
        organization: "HPS",
        start: "2026-06",
        end: "2026-08",
      },
      {
        title: "Portail mobilité",
        kind: "project",
        organization: "",
        start: "2025",
        end: "",
      },
    ],
  },
  {
    id: "reference-employment",
    skills: ["React", "SQL", "Python"],
    rows: [
      [
        heading("EXPÉRIENCES PROFESSIONNELLES"),
        row("Développeur web", true),
        row("Studio Azur"),
        row("2020 – 2022"),
        row("Conception React et SQL."),
        row("Ingénieur logiciel", true),
        row("Entreprise Boréale"),
        row("2023 – 2025"),
        row("Développement Python."),
        row("Architecte logiciel", true),
        row("Société Delta"),
        row("Depuis septembre 2025"),
        row("Conception de services SQL."),
      ],
    ],
    expected: [
      {
        title: "Développeur web",
        kind: "employment",
        organization: "Studio Azur",
        start: "2020",
        end: "2022",
      },
      {
        title: "Ingénieur logiciel",
        kind: "employment",
        organization: "Entreprise Boréale",
        start: "2023",
        end: "2025",
      },
      {
        title: "Architecte logiciel",
        kind: "employment",
        organization: "Société Delta",
        start: "2025-09",
        end: "",
        ongoing: true,
      },
    ],
  },
  {
    id: "reference-overlap",
    skills: ["Python"],
    rows: [
      [
        heading("FORMATION"),
        row("Master Data", true),
        row("Université Atlas"),
        row("2024 – 2026"),
        heading("STAGES"),
        row("Stage Data", true),
        row("Laboratoire Azur"),
        row("06/2025 – 08/2025"),
        row("Analyse Python."),
      ],
    ],
    expected: [
      {
        title: "Master Data",
        kind: "education",
        organization: "Université Atlas",
        start: "2024",
        end: "2026",
      },
      {
        title: "Stage Data",
        kind: "internship",
        organization: "Laboratoire Azur",
        start: "2025-06",
        end: "2025-08",
      },
    ],
  },
  {
    id: "reference-certifications",
    skills: [],
    rows: [
      [
        heading("CERTIFICATIONS"),
        row("Cloud Associate", true),
        row("Institut Atlas"),
        row("2023"),
        row("Security Fundamentals", true),
        row("Académie Azur"),
        row("2024"),
        row("Data Analyst Certificate", true),
        row("Université Sigma"),
      ],
    ],
    expected: [
      {
        title: "Cloud Associate",
        kind: "certification",
        organization: "Institut Atlas",
        start: "2023",
        end: "",
      },
      {
        title: "Security Fundamentals",
        kind: "certification",
        organization: "Académie Azur",
        start: "2024",
        end: "",
      },
      {
        title: "Data Analyst Certificate",
        kind: "certification",
        organization: "Université Sigma",
        start: "",
        end: "",
      },
    ],
  },
  {
    id: "reference-partial",
    skills: ["Java"],
    rows: [
      [
        heading("FORMATION"),
        row("Licence informatique", true),
        row("Université Delta"),
        row("2023 – 2025"),
        heading("PROJETS"),
        row("Portail citoyen", true),
        row("2025-09"),
        row("Application Java."),
        row("Atlas numérique", true),
        row("Prototype local sans date."),
      ],
    ],
    expected: [
      {
        title: "Licence informatique",
        kind: "education",
        organization: "Université Delta",
        start: "2023",
        end: "2025",
      },
      {
        title: "Portail citoyen",
        kind: "project",
        organization: "",
        start: "2025-09",
        end: "",
      },
      {
        title: "Atlas numérique",
        kind: "project",
        organization: "",
        start: "",
        end: "",
      },
    ],
  },
  {
    id: "reference-multipage",
    multipage: true,
    skills: ["SQL", "Python"],
    rows: [
      [
        heading("FORMATION"),
        row("Master informatique", true),
        row("Université Atlas"),
        row("2020–2022"),
        heading("EXPÉRIENCES"),
        row("Analyste informatique", true),
        row("Entreprise Azur"),
        row("2023–2024"),
        row("Analyse SQL."),
      ],
      [
        heading("PROJETS"),
        row("Prévisions météo", true),
        row("2025"),
        row("Modèles Python."),
      ],
    ],
    expected: [
      {
        title: "Master informatique",
        kind: "education",
        organization: "Université Atlas",
        start: "2020",
        end: "2022",
      },
      {
        title: "Analyste informatique",
        kind: "employment",
        organization: "Entreprise Azur",
        start: "2023",
        end: "2024",
      },
      {
        title: "Prévisions météo",
        kind: "project",
        organization: "",
        start: "2025",
        end: "",
      },
    ],
  },
  { id: "reference-image", image: true, rows: [], expected: [], skills: [] },
  {
    id: "reference-bilingual",
    skills: ["Python", "SQL"],
    rows: [
      [
        heading("EDUCATION"),
        row("Bachelor Computer Science", true),
        row("Atlas University"),
        row("2021 – 2024"),
        heading("INTERNSHIPS"),
        row("Software Developer Intern", true),
        row("Sigma Labs"),
        row("June – August 2024"),
        row("Built Python services."),
        heading("TECHNICALSKILLS"),
        row("Python, SQL"),
        heading("LANGUAGES"),
        row("French, English"),
      ],
    ],
    expected: [
      {
        title: "Bachelor Computer Science",
        kind: "education",
        organization: "Atlas University",
        start: "2021",
        end: "2024",
      },
      {
        title: "Software Developer Intern",
        kind: "internship",
        organization: "Sigma Labs",
        start: "2024-06",
        end: "2024-08",
      },
    ],
  },
];
export async function referencePDF(cv: ReferenceCV) {
  if (cv.image) return imageOnlyPDF();
  const doc = await PDFDocument.create();
  const regular = await doc.embedFont(StandardFonts.Helvetica);
  const bold = await doc.embedFont(StandardFonts.HelveticaBold);
  let page = doc.addPage([595, 842]);
  page.drawText("Profil fictif de référence", {
    x: 32,
    y: 810,
    size: 16,
    font: bold,
  });
  cv.rows.forEach((rows, col) => {
    if (cv.multipage && col) page = doc.addPage([595, 842]);
    let y = 770 - (cv.columns ? col * 5 : 0);
    for (const r of rows) {
      if (r.heading) y -= 9;
      page.drawText(r.text, {
        x: cv.columns && col ? 298 : 32,
        y,
        size: r.heading ? 10 : r.title ? 9.5 : 9,
        font: r.heading || r.title ? bold : regular,
      });
      y -= 17;
    }
  });
  return doc.save();
}
