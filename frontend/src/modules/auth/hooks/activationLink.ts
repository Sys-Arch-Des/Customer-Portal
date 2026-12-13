export function readActivationLink(search: string, hash: string) {
  const query = new URLSearchParams(search);
  const fragment = new URLSearchParams(hash.slice(1));
  return query.get('token') ?? fragment.get('activationToken') ?? query.get('activationToken');
}
