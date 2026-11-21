import { DepositConfirmation } from "@/features/public-deposit";
export default async function Page({
  searchParams,
}: {
  searchParams: Promise<{ id?: string }>;
}) {
  const { id } = await searchParams;
  return <DepositConfirmation id={id} />;
}
