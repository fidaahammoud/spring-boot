/** account-service `Account`. Balance is an integer amount (no currency stored by the backend). */
export interface Account {
  id: number;
  number: string;
  balance: number;
  customerId: number;
}

/** Body of `POST /account/` and `PUT /account/` (id required for updates). */
export interface AccountPayload {
  id?: number;
  number: string;
  balance: number;
  customerId: number;
}
