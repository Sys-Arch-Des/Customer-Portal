import { useState, type ComponentPropsWithoutRef } from 'react';

export function AuthPasswordInput(props: Omit<ComponentPropsWithoutRef<'input'>, 'type'>) {
  const [visible, setVisible] = useState(false);

  return (
    <div className="rs-auth__password">
      <input {...props} type={visible ? 'text' : 'password'} />
      <button
        className="rs-auth__password-toggle"
        type="button"
        aria-controls={props.id}
        aria-label={props.name === 'repeatPassword'
          ? (visible ? 'Hide repeated password' : 'Show repeated password')
          : (visible ? 'Hide password' : 'Show password')}
        onClick={() => setVisible(!visible)}
      >
        {visible ? 'Hide' : 'Show'}
      </button>
    </div>
  );
}
