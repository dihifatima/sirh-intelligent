import { PDFDocument, StandardFonts, rgb } from "pdf-lib";

export const cvAlice = [
  "Alice Martin",
  "Développeuse Frontend",
  "alice.martin@example.test",
  "Ville : Marrakech",
  "Téléphone : 06 11 22 33 44",
  "3 ans d'expérience",
  "Disponibilité : immédiate",
  "FORMATION",
  "2017 - 2020 | Licence Informatique | Université Atlas",
  "Algorithmique, SQL et conception logicielle.",
  "EXPÉRIENCES PROFESSIONNELLES",
  "Développeuse Frontend | Atlas Logiciels",
  "2022-03 - Présent",
  "Développement d'interfaces React et TypeScript.",
  "STAGES",
  "juin 2021 - septembre 2021 | Stage développement | Studio Azur",
  "Création de pages HTML et CSS.",
  "CERTIFICATIONS",
  "2023 | Certification AWS | Amazon Web Services",
  "PROJETS",
  "2024-02 - 2024-06 | Portail RH",
  "Application React et SQL.",
  "COMPÉTENCES TECHNIQUES",
  "React, TypeScript, HTML, CSS, SQL, AWS",
  "LANGUES",
  "Français, Anglais",
];
export const cvBilal = [
  "Bilal Mansouri",
  "Data Engineer",
  "bilal.mansouri@example.test",
  "Localisation : Rabat",
  "FORMATION",
  "2015 - 2018 | Master Statistiques | Université Boréale",
  "Analyse statistique et programmation Python.",
  "EXPÉRIENCES",
  "2020-01 - 2022-12 | Data Engineer | Boréal Data",
  "Conception de pipelines Python et Spark.",
  "STAGES",
  "2018-04 - 2018-08 | Stage Data | Laboratoire Delta",
  "Analyse SQL et Python.",
  "PROJETS",
  "2023 | Prévision énergétique",
  "Modèles Python et Pandas.",
  "CERTIFICATIONS",
  "2024-05 | Certification Databricks | Databricks Academy",
  "COMPÉTENCES",
  "Python, Spark, Pandas, SQL, Databricks",
];
export async function textPDF(
  lines: string[],
  options: { columns?: boolean; pages?: number; lineHeight?: number } = {},
) {
  const doc = await PDFDocument.create();
  const font = await doc.embedFont(StandardFonts.Helvetica);
  doc.setTitle("CV fictif de test — aucune personne réelle");
  for (let n = 0; n < (options.pages ?? 1); n++) {
    const page = doc.addPage([595, 842]);
    lines.forEach((line, index) =>
      page.drawText(line, {
        x: options.columns && index >= Math.ceil(lines.length / 2) ? 320 : 40,
        y:
          800 -
          (options.columns ? index % Math.ceil(lines.length / 2) : index) *
            (options.lineHeight ?? 25),
        size: options.columns ? 9 : 11,
        font,
      }),
    );
  }
  return doc.save();
}
export async function imageOnlyPDF() {
  const doc = await PDFDocument.create();
  const page = doc.addPage([595, 842]);
  page.drawRectangle({
    x: 40,
    y: 40,
    width: 500,
    height: 700,
    color: rgb(0.92, 0.94, 0.96),
  });
  const image = await doc.embedPng(
    Buffer.from(
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Wl6VYkAAAAASUVORK5CYII=",
      "base64",
    ),
  );
  page.drawImage(image, { x: 45, y: 45, width: 490, height: 690 });
  return doc.save();
}

/** Staggered columns, fragmented/spaced headings, right-aligned dates and a full-width header. */
export async function modernCVPDF() {
  const doc = await PDFDocument.create();
  const font = await doc.embedFont(StandardFonts.Helvetica);
  const bold = await doc.embedFont(StandardFonts.HelveticaBold);
  const page = doc.addPage([595, 842]);
  const draw = (
    text: string,
    x: number,
    y: number,
    size = 9,
    heading = false,
  ) => page.drawText(text, { x, y, size, font: heading ? bold : font });
  draw("Nora El Amrani", 36, 804, 19, true);
  draw("Ingénieure informatique", 36, 779, 12);
  draw("nora@example.test", 36, 757);
  draw("• COMPÉTENCES TECHNIQUES", 36, 724, 10, true);
  draw("Langages : Python, Java, SQL", 36, 704);
  draw("Outils : Git, Docker, React.js", 36, 688);
  draw("• F O R M A T I O N S", 36, 653, 10, true);
  draw("2025–2026", 36, 633);
  draw("Master Informatique", 36, 617, 10, true);
  draw("Université Atlas", 36, 601);
  draw("2022–2025", 36, 575);
  draw("Licence Informatique", 36, 559, 10, true);
  draw("Faculté des Sciences", 36, 543);
  draw("• CERTIFICATIONS", 36, 504, 10, true);
  draw("AWS Cloud Practitioner", 36, 484, 10, true);
  draw("Amazon Web Services", 36, 468);
  draw("2024", 36, 452);
  draw("Certification Python", 36, 421, 10, true);
  draw("Institut Delta", 36, 405);
  draw("2025", 36, 389);
  draw("• EXPÉRIENCES", 280, 731, 11, true);
  draw("PROFESSIONNELLES", 280, 717, 11, true);
  draw("Développeuse web", 280, 694, 10, true);
  draw("Depuis 2025", 475, 694, 8);
  draw("Studio Boréal", 280, 678);
  draw("Conception de services Python et SQL.", 280, 662);
  draw("• STAGES / INTERNSHIPS", 280, 628, 11, true);
  draw("Stage développement", 280, 606, 10, true);
  draw("Juin 2026 – Août 2026", 280, 590);
  draw("Entreprise Azur", 280, 574);
  draw("Développement de tableaux React et Docker.", 280, 558);
  draw("Stage Data", 280, 529, 10, true);
  draw("06/2024 – 08/2024", 280, 513);
  draw("Laboratoire Sigma", 280, 497);
  draw("Analyse de données Python.", 280, 481);
  draw("• PROJETS ACADÉMIQUES", 280, 445, 11, true);
  draw("Portail étudiant", 280, 423, 10, true);
  draw("Septembre 2024 – Présent", 280, 407);
  draw("Application Java et SQL.", 280, 391);
  draw("Observatoire météo", 280, 361, 10, true);
  draw("2023", 280, 345);
  draw("Visualisation Python et React.", 280, 329);
  draw("• LANGUES", 36, 350, 10, true);
  draw("Français, Anglais", 36, 330);
  return doc.save();
}
