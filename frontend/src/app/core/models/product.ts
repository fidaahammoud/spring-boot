/** product-service `Product`. Price is an integer amount. */
export interface Product {
  id: number;
  name: string;
  price: number;
}

export interface ProductPayload {
  id?: number;
  name: string;
  price: number;
}
