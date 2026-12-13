import { terminalLink } from "../device-handoff/terminal-link.mjs";
import { signedInAccount, enable } from "./windows-terminal.mjs";

export function enrollment(config, {link = terminalLink(config), user = signedInAccount, install = enable} = {}) {
  return {
    async pending() {
      const rows = await link.incoming();
      if (!rows.length) return {requests:[]};
      const account = await user();
      if (!account) return {requests:[]};
      return {...account,requests:rows.map(({gatewayId,name,ip,fingerprint,accepted}) =>
        ({gatewayId,name,ip,fingerprint,accepted}))};
    },
    async confirm(input) {
      const actor = await user();
      if (!actor || actor.account!==input?.account) return {ok:false,code:"ACCOUNT_CHANGED"};
      if (actor.administrator && input.administrator!==true) return {ok:false,code:"ADMIN_CONFIRMATION_REQUIRED"};
      return link.approve({...input,administrator:actor.administrator},install);
    },
  };
}
