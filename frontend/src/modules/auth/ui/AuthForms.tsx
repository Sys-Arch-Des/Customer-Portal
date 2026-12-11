import { useTextField } from '../../../headless/text-field/useTextField';
import { useSelect, type SelectOption } from '../../../headless/select/useSelect';
import { useButton } from '../../../headless/button/useButton';
import { useActivate } from '../hooks/useActivate';
import { useLogin } from '../hooks/useLogin';
import { useLogout } from '../hooks/useLogout';
import { useRegister } from '../hooks/useRegister';
import './auth-forms.css';

const COUNTRY_CODES = `AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN BO BQ BR BS BT BV BW BY BZ CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG EH ER ES ET FI FJ FK FM FO FR GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GS GT GU GW GY HK HM HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM JO JP KE KG KH KI KM KN KP KR KW KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS MT MU MV MW MX MY MZ NA NC NE NF NG NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM PN PR PS PT PW PY QA RE RO RS RU RW SA SB SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC TD TF TG TH TJ TK TL TM TN TO TR TT TV TW TZ UA UG UM US UY UZ VA VC VE VG VI VN VU WF WS YE YT ZA ZM ZW`;
const countryNames = new Intl.DisplayNames(['en'], { type: 'region' });
const countries: SelectOption[] = COUNTRY_CODES.split(' ')
  .map((code) => ({ value: code, label: countryNames.of(code) ?? code }))
  .sort((left, right) => left.label.localeCompare(right.label));

interface TextInputProps {
  id: string;
  label: string;
  name: string;
  value: string;
  onChange: (value: string) => void;
  error?: string;
  type?: 'text' | 'email' | 'password' | 'tel';
  autoComplete?: string;
  inputMode?: 'email' | 'tel' | 'text';
}

function TextInput({ id, label, name, value, onChange, error, type = 'text', autoComplete, inputMode }: TextInputProps) {
  const field = useTextField({
    id,
    name,
    type,
    value,
    onValueChange: onChange,
    required: true,
  });
  const displayedError = error || field.error;
  const describedBy = displayedError ? `${id}-error` : undefined;
  return (
    <div className="auth-field">
      <label htmlFor={id}>{label}</label>
      <input
        {...field}
        autoComplete={autoComplete}
        inputMode={inputMode}
        aria-invalid={Boolean(displayedError)}
        aria-describedby={describedBy}
        className="auth-field__input"
      />
      {displayedError && <p className="auth-field__error" id={describedBy}>{displayedError}</p>}
    </div>
  );
}

function CountrySelect({ value, onChange, error }: { value: string; onChange: (value: string) => void; error?: string }) {
  const select = useSelect({ value, options: countries, onValueChange: onChange, required: true, allowEmpty: false });
  const displayedError = error || select.error;
  return (
    <div className="auth-field">
      <label htmlFor="countryCode">Country of residence</label>
      <select
        id="countryCode"
        name="countryCode"
        {...select}
        aria-invalid={Boolean(displayedError)}
        aria-describedby={displayedError ? 'countryCode-error' : undefined}
        className="auth-field__input"
      >
        <option value="">Choose a country</option>
        {countries.map((country) => <option key={country.value} value={country.value}>{country.label}</option>)}
      </select>
      {displayedError && <p className="auth-field__error" id="countryCode-error">{displayedError}</p>}
    </div>
  );
}

function SubmitButton({ label, busy }: { label: string; busy: boolean }) {
  const button = useButton({ type: 'submit', loading: busy });
  return <button {...button} className="auth-form__submit">{busy ? 'Please wait…' : label}</button>;
}

function FormMessage({ message }: { message: string }) {
  return message ? <p className="auth-form__message" role="alert">{message}</p> : null;
}

export function RegisterForm() {
  const form = useRegister();
  return (
    <section className="auth-card" aria-labelledby="register-title">
      <p className="auth-card__eyebrow">CREATE YOUR ACCOUNT</p>
      <h1 id="register-title">Join RoomScanner</h1>
      <p className="auth-card__intro">Use your details to create a customer account. We’ll email you an activation code.</p>
      <form className="auth-form" onSubmit={form.submit} noValidate>
        <TextInput id="displayName" label="Full name" name="displayName" autoComplete="name" value={form.values.displayName} onChange={(value) => form.change('displayName', value)} error={form.fieldErrors.displayName} />
        <TextInput id="email" label="Email address" name="email" type="email" inputMode="email" autoComplete="email" value={form.values.email} onChange={(value) => form.change('email', value)} error={form.fieldErrors.email} />
        <TextInput id="phone" label="Phone number" name="phone" type="tel" inputMode="tel" autoComplete="tel" value={form.values.phone} onChange={(value) => form.change('phone', value)} error={form.fieldErrors.phone} />
        <CountrySelect value={form.values.countryCode} onChange={(value) => form.change('countryCode', value)} error={form.fieldErrors.countryCode} />
        <TextInput id="password" label="Password" name="password" type="password" autoComplete="new-password" value={form.values.password} onChange={(value) => form.change('password', value)} error={form.fieldErrors.password} />
        <FormMessage message={form.message} />
        <SubmitButton label="Create account" busy={form.isSubmitting} />
      </form>
    </section>
  );
}

export function ActivateForm() {
  const form = useActivate();
  return (
    <section className="auth-card" aria-labelledby="activate-title">
      <p className="auth-card__eyebrow">ONE MORE STEP</p>
      <h1 id="activate-title">Activate your account</h1>
      <p className="auth-card__intro">Enter the code sent to your email. The code stays in this form and is never added to the URL.</p>
      <form className="auth-form" onSubmit={form.submit} noValidate>
        <TextInput id="email" label="Email address" name="email" type="email" inputMode="email" autoComplete="email" value={form.email} onChange={form.changeEmail} error={form.fieldErrors.email} />
        <TextInput id="code" label="Activation code" name="code" autoComplete="one-time-code" value={form.code} onChange={form.changeCode} error={form.fieldErrors.code} />
        <FormMessage message={form.message} />
        <SubmitButton label="Activate account" busy={form.isSubmitting} />
      </form>
    </section>
  );
}

export function LoginForm() {
  const form = useLogin();
  return (
    <section className="auth-card" aria-labelledby="login-title">
      <p className="auth-card__eyebrow">WELCOME BACK</p>
      <h1 id="login-title">Sign in</h1>
      <p className="auth-card__intro">Use your registered email address or phone number.</p>
      <form className="auth-form" onSubmit={form.submit} noValidate>
        <TextInput id="identifier" label="Email or phone number" name="identifier" autoComplete="username" value={form.identifier} onChange={form.changeIdentifier} error={form.fieldErrors.identifier} />
        <TextInput id="password" label="Password" name="password" type="password" autoComplete="current-password" value={form.password} onChange={form.changePassword} error={form.fieldErrors.password} />
        <FormMessage message={form.message} />
        <SubmitButton label="Sign in" busy={form.isSubmitting} />
      </form>
    </section>
  );
}

export function LogoutPanel() {
  const form = useLogout();
  const button = useButton({ type: 'button', loading: form.isSubmitting, onPress: () => { void form.logout(); } });
  return (
    <section className="auth-card" aria-labelledby="logout-title">
      <p className="auth-card__eyebrow">SESSION</p>
      <h1 id="logout-title">Sign out</h1>
      <p className="auth-card__intro">Signing out revokes this refresh session and clears the saved session from this tab.</p>
      <button {...button} className="auth-form__submit">{form.isSubmitting ? 'Signing out…' : 'Sign out'}</button>
      <FormMessage message={form.message} />
    </section>
  );
}
