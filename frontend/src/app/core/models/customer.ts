// Data types: Customer, CustomerType and the create/update payload (match customer-service JSON).

import { Account } from './account';

/** Customer category; drives the customer-type part of the order discount. */
export type CustomerType = 'NEW' | 'REGULAR' | 'VIP';

export const CUSTOMER_TYPES: readonly CustomerType[] = ['NEW', 'REGULAR', 'VIP'];

/** customer-service `Customer`. `accounts` is only filled by `GET /customer/withAccounts/{id}`. */
export interface Customer {
  id: number;
  name: string;
  type: CustomerType;
  accounts: Account[];
}

/** Body of `POST /customer/` (id is generated) and `PUT /customer/` (id required). */
export interface CustomerPayload {
  id?: number;
  name: string;
  type: CustomerType;
}
