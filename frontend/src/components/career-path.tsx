"use client";
import { useMemo } from "react";
import type { CareerEvent } from "@/lib/types";
import { orderCareerEvents } from "@/services/career";
import { CareerJourney } from "./career-journey";
/** Compatibility adapter: prepare chronology before passing it to the renderer. */
export function CareerPath({ events }: { events: CareerEvent[] }) {
  const timeline = useMemo(() => orderCareerEvents(events), [events]);
  return <CareerJourney timeline={timeline} />;
}
