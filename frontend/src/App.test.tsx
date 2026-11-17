import { render, screen } from "@testing-library/react";
import App from "./App";

test("affiche le titre et la barre de recherche", () => {
  render(<App />);
  expect(screen.getByText("SIRH Intelligent")).toBeInTheDocument();
  expect(screen.getByPlaceholderText(/Rechercher un profil/)).toBeInTheDocument();
});
