import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ArtifactKind_JsonCodec, ArtifactKind_UEBACodec } from './ArtifactKind.js';
import { ArtifactPatch_JsonCodec, ArtifactPatch_UEBACodec } from './ArtifactPatch.js';
import { CatalogueQuery_JsonCodec, CatalogueQuery_UEBACodec } from './CatalogueQuery.js';
import { ManifestEntry_JsonCodec, ManifestEntry_UEBACodec } from './ManifestEntry.js';
import { SearchQuery_JsonCodec, SearchQuery_UEBACodec } from './SearchQuery.js';
import { ValueChange_JsonCodec, ValueChange_UEBACodec } from './ValueChange.js';
import { Visibility_JsonCodec, Visibility_UEBACodec } from './Visibility.js';
export const Command = {
    BaboonDomainVersion: '1.0.0',
    BaboonDomainIdentifier: 'manure.api',
    BaboonTypeIdentifier: 'manure.api/:#Command',
    BaboonSameInVersions: ["1.0.0"],
    BaboonForwardReadable: { "1.0.0": "identical" },
    BaboonMinReaderVersions: { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" },
    BaboonAdtTypeIdentifier: 'manure.api/:#Command',
    jsonCodec() {
        return Command_JsonCodec.instance;
    },
    binCodec() {
        return Command_UEBACodec.instance;
    }
};
export class Command_Version {
    $type = 'manure.api/[manure.api/:#Command]#Version';
    constructor() {
    }
    toJSON() {
        return {};
    }
    with(overrides) {
        return new Command_Version();
    }
    static fromPlain(obj) {
        return new Command_Version();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Version.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Version.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Version';
    baboonTypeIdentifier() {
        return Command_Version.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_Version.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_Version.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_Version.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Version.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_Version_JsonCodec.instance;
    }
    static binCodec() {
        return Command_Version_UEBACodec.instance;
    }
}
export class Command_Version_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_Version_JsonCodec.lazyInstance.value) {
            return Command_Version_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {};
    }
    decode(ctx, json) {
        if (this !== Command_Version_JsonCodec.lazyInstance.value) {
            return Command_Version_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_Version();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Version_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Version_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Version';
    baboonTypeIdentifier() {
        return Command_Version_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Version_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Version_JsonCodec());
    static get instance() {
        return Command_Version_JsonCodec.lazyInstance.value;
    }
}
export class Command_Version_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_Version_UEBACodec.lazyInstance.value) {
            Command_Version_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_Version_UEBACodec.lazyInstance.value) {
            return Command_Version_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        return new Command_Version();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Version_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Version_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Version';
    baboonTypeIdentifier() {
        return Command_Version_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Version_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Version_UEBACodec());
    static get instance() {
        return Command_Version_UEBACodec.lazyInstance.value;
    }
}
export class Command_GetCapabilities {
    $type = 'manure.api/[manure.api/:#Command]#GetCapabilities';
    constructor() {
    }
    toJSON() {
        return {};
    }
    with(overrides) {
        return new Command_GetCapabilities();
    }
    static fromPlain(obj) {
        return new Command_GetCapabilities();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetCapabilities.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetCapabilities.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetCapabilities';
    baboonTypeIdentifier() {
        return Command_GetCapabilities.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_GetCapabilities.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_GetCapabilities.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_GetCapabilities.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetCapabilities.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_GetCapabilities_JsonCodec.instance;
    }
    static binCodec() {
        return Command_GetCapabilities_UEBACodec.instance;
    }
}
export class Command_GetCapabilities_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_GetCapabilities_JsonCodec.lazyInstance.value) {
            return Command_GetCapabilities_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {};
    }
    decode(ctx, json) {
        if (this !== Command_GetCapabilities_JsonCodec.lazyInstance.value) {
            return Command_GetCapabilities_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_GetCapabilities();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetCapabilities_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetCapabilities_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetCapabilities';
    baboonTypeIdentifier() {
        return Command_GetCapabilities_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetCapabilities_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetCapabilities_JsonCodec());
    static get instance() {
        return Command_GetCapabilities_JsonCodec.lazyInstance.value;
    }
}
export class Command_GetCapabilities_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_GetCapabilities_UEBACodec.lazyInstance.value) {
            Command_GetCapabilities_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_GetCapabilities_UEBACodec.lazyInstance.value) {
            return Command_GetCapabilities_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        return new Command_GetCapabilities();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetCapabilities_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetCapabilities_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetCapabilities';
    baboonTypeIdentifier() {
        return Command_GetCapabilities_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetCapabilities_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetCapabilities_UEBACodec());
    static get instance() {
        return Command_GetCapabilities_UEBACodec.lazyInstance.value;
    }
}
export class Command_Login {
    $type = 'manure.api/[manure.api/:#Command]#Login';
    _token;
    constructor(token) {
        this._token = token;
    }
    get token() {
        return this._token;
    }
    toJSON() {
        return {
            token: this._token
        };
    }
    with(overrides) {
        return new Command_Login('token' in overrides ? overrides.token : this._token);
    }
    static fromPlain(obj) {
        return new Command_Login(obj.token);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Login.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Login.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Login';
    baboonTypeIdentifier() {
        return Command_Login.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_Login.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_Login.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_Login.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Login.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_Login_JsonCodec.instance;
    }
    static binCodec() {
        return Command_Login_UEBACodec.instance;
    }
}
export class Command_Login_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_Login_JsonCodec.lazyInstance.value) {
            return Command_Login_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "token": value.token,
        };
    }
    decode(ctx, json) {
        if (this !== Command_Login_JsonCodec.lazyInstance.value) {
            return Command_Login_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_Login(obj["token"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Login_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Login_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Login';
    baboonTypeIdentifier() {
        return Command_Login_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Login_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Login_JsonCodec());
    static get instance() {
        return Command_Login_JsonCodec.lazyInstance.value;
    }
}
export class Command_Login_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_Login_UEBACodec.lazyInstance.value) {
            Command_Login_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.token);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.token);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_Login_UEBACodec.lazyInstance.value) {
            return Command_Login_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const token = BinTools.readString(reader);
        return new Command_Login(token);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Login_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Login_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Login';
    baboonTypeIdentifier() {
        return Command_Login_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Login_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Login_UEBACodec());
    static get instance() {
        return Command_Login_UEBACodec.lazyInstance.value;
    }
}
export class Command_Logout {
    $type = 'manure.api/[manure.api/:#Command]#Logout';
    constructor() {
    }
    toJSON() {
        return {};
    }
    with(overrides) {
        return new Command_Logout();
    }
    static fromPlain(obj) {
        return new Command_Logout();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Logout.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Logout.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Logout';
    baboonTypeIdentifier() {
        return Command_Logout.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_Logout.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_Logout.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_Logout.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Logout.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_Logout_JsonCodec.instance;
    }
    static binCodec() {
        return Command_Logout_UEBACodec.instance;
    }
}
export class Command_Logout_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_Logout_JsonCodec.lazyInstance.value) {
            return Command_Logout_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {};
    }
    decode(ctx, json) {
        if (this !== Command_Logout_JsonCodec.lazyInstance.value) {
            return Command_Logout_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_Logout();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Logout_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Logout_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Logout';
    baboonTypeIdentifier() {
        return Command_Logout_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Logout_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Logout_JsonCodec());
    static get instance() {
        return Command_Logout_JsonCodec.lazyInstance.value;
    }
}
export class Command_Logout_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_Logout_UEBACodec.lazyInstance.value) {
            Command_Logout_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_Logout_UEBACodec.lazyInstance.value) {
            return Command_Logout_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        return new Command_Logout();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Logout_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Logout_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Logout';
    baboonTypeIdentifier() {
        return Command_Logout_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Logout_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Logout_UEBACodec());
    static get instance() {
        return Command_Logout_UEBACodec.lazyInstance.value;
    }
}
export class Command_Whoami {
    $type = 'manure.api/[manure.api/:#Command]#Whoami';
    constructor() {
    }
    toJSON() {
        return {};
    }
    with(overrides) {
        return new Command_Whoami();
    }
    static fromPlain(obj) {
        return new Command_Whoami();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Whoami.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Whoami.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Whoami';
    baboonTypeIdentifier() {
        return Command_Whoami.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_Whoami.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_Whoami.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_Whoami.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Whoami.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_Whoami_JsonCodec.instance;
    }
    static binCodec() {
        return Command_Whoami_UEBACodec.instance;
    }
}
export class Command_Whoami_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_Whoami_JsonCodec.lazyInstance.value) {
            return Command_Whoami_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {};
    }
    decode(ctx, json) {
        if (this !== Command_Whoami_JsonCodec.lazyInstance.value) {
            return Command_Whoami_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_Whoami();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Whoami_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Whoami_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Whoami';
    baboonTypeIdentifier() {
        return Command_Whoami_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Whoami_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Whoami_JsonCodec());
    static get instance() {
        return Command_Whoami_JsonCodec.lazyInstance.value;
    }
}
export class Command_Whoami_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_Whoami_UEBACodec.lazyInstance.value) {
            Command_Whoami_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_Whoami_UEBACodec.lazyInstance.value) {
            return Command_Whoami_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        return new Command_Whoami();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Whoami_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Whoami_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Whoami';
    baboonTypeIdentifier() {
        return Command_Whoami_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Whoami_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Whoami_UEBACodec());
    static get instance() {
        return Command_Whoami_UEBACodec.lazyInstance.value;
    }
}
export class Command_ListArtifacts {
    $type = 'manure.api/[manure.api/:#Command]#ListArtifacts';
    _query;
    constructor(query) {
        this._query = query;
    }
    get query() {
        return this._query;
    }
    toJSON() {
        return {
            query: this._query
        };
    }
    with(overrides) {
        return new Command_ListArtifacts('query' in overrides ? overrides.query : this._query);
    }
    static fromPlain(obj) {
        return new Command_ListArtifacts(obj.query);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_ListArtifacts.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_ListArtifacts.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListArtifacts';
    baboonTypeIdentifier() {
        return Command_ListArtifacts.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_ListArtifacts.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_ListArtifacts.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_ListArtifacts.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_ListArtifacts.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_ListArtifacts_JsonCodec.instance;
    }
    static binCodec() {
        return Command_ListArtifacts_UEBACodec.instance;
    }
}
export class Command_ListArtifacts_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_ListArtifacts_JsonCodec.lazyInstance.value) {
            return Command_ListArtifacts_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "query": CatalogueQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        };
    }
    decode(ctx, json) {
        if (this !== Command_ListArtifacts_JsonCodec.lazyInstance.value) {
            return Command_ListArtifacts_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_ListArtifacts(CatalogueQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_ListArtifacts_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_ListArtifacts_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListArtifacts';
    baboonTypeIdentifier() {
        return Command_ListArtifacts_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_ListArtifacts_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_ListArtifacts_JsonCodec());
    static get instance() {
        return Command_ListArtifacts_JsonCodec.lazyInstance.value;
    }
}
export class Command_ListArtifacts_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_ListArtifacts_UEBACodec.lazyInstance.value) {
            Command_ListArtifacts_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                CatalogueQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            CatalogueQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_ListArtifacts_UEBACodec.lazyInstance.value) {
            return Command_ListArtifacts_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = CatalogueQuery_UEBACodec.instance.decode(ctx, reader);
        return new Command_ListArtifacts(query);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_ListArtifacts_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_ListArtifacts_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListArtifacts';
    baboonTypeIdentifier() {
        return Command_ListArtifacts_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_ListArtifacts_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_ListArtifacts_UEBACodec());
    static get instance() {
        return Command_ListArtifacts_UEBACodec.lazyInstance.value;
    }
}
export class Command_InitUpload {
    $type = 'manure.api/[manure.api/:#Command]#InitUpload';
    _name;
    _kind;
    _visibility;
    _expiresInSeconds;
    _files;
    _tags;
    _hostname;
    _projectPath;
    constructor(name, kind, visibility, expiresInSeconds, files, tags, hostname, projectPath) {
        this._name = name;
        this._kind = kind;
        this._visibility = visibility;
        this._expiresInSeconds = expiresInSeconds;
        this._files = files;
        this._tags = tags;
        this._hostname = hostname;
        this._projectPath = projectPath;
    }
    get name() {
        return this._name;
    }
    get kind() {
        return this._kind;
    }
    get visibility() {
        return this._visibility;
    }
    get expiresInSeconds() {
        return this._expiresInSeconds;
    }
    get files() {
        return this._files;
    }
    get tags() {
        return this._tags;
    }
    get hostname() {
        return this._hostname;
    }
    get projectPath() {
        return this._projectPath;
    }
    toJSON() {
        return {
            name: this._name,
            kind: this._kind,
            visibility: this._visibility,
            expiresInSeconds: this._expiresInSeconds !== undefined ? this._expiresInSeconds : undefined,
            files: this._files,
            tags: this._tags,
            hostname: this._hostname !== undefined ? this._hostname : undefined,
            projectPath: this._projectPath !== undefined ? this._projectPath : undefined
        };
    }
    with(overrides) {
        return new Command_InitUpload('name' in overrides ? overrides.name : this._name, 'kind' in overrides ? overrides.kind : this._kind, 'visibility' in overrides ? overrides.visibility : this._visibility, 'expiresInSeconds' in overrides ? overrides.expiresInSeconds : this._expiresInSeconds, 'files' in overrides ? overrides.files : this._files, 'tags' in overrides ? overrides.tags : this._tags, 'hostname' in overrides ? overrides.hostname : this._hostname, 'projectPath' in overrides ? overrides.projectPath : this._projectPath);
    }
    static fromPlain(obj) {
        return new Command_InitUpload(obj.name, obj.kind, obj.visibility, obj.expiresInSeconds, obj.files, obj.tags, obj.hostname, obj.projectPath);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_InitUpload.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_InitUpload.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#InitUpload';
    baboonTypeIdentifier() {
        return Command_InitUpload.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_InitUpload.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_InitUpload.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_InitUpload.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_InitUpload.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_InitUpload_JsonCodec.instance;
    }
    static binCodec() {
        return Command_InitUpload_UEBACodec.instance;
    }
}
export class Command_InitUpload_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_InitUpload_JsonCodec.lazyInstance.value) {
            return Command_InitUpload_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "name": value.name,
            "kind": ArtifactKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "visibility": Visibility_JsonCodec.instance.encode(BaboonCodecContext.Default, value.visibility),
            "expiresInSeconds": value.expiresInSeconds === undefined ? null : value.expiresInSeconds,
            "files": Array.from(value.files).map(item => ManifestEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "tags": Array.from(value.tags),
            "hostname": value.hostname === undefined ? null : value.hostname,
            "projectPath": value.projectPath === undefined ? null : value.projectPath,
        };
    }
    decode(ctx, json) {
        if (this !== Command_InitUpload_JsonCodec.lazyInstance.value) {
            return Command_InitUpload_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_InitUpload(obj["name"], ArtifactKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]), Visibility_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["visibility"]), obj["expiresInSeconds"] === undefined || obj["expiresInSeconds"] === null ? undefined : obj["expiresInSeconds"] === undefined || obj["expiresInSeconds"] === null ? undefined : BaboonJsonDecode.i32(obj["expiresInSeconds"]), obj["files"].map(item => ManifestEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)), obj["tags"].map(item => item), obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"], obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_InitUpload_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_InitUpload_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#InitUpload';
    baboonTypeIdentifier() {
        return Command_InitUpload_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_InitUpload_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_InitUpload_JsonCodec());
    static get instance() {
        return Command_InitUpload_JsonCodec.lazyInstance.value;
    }
}
export class Command_InitUpload_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_InitUpload_UEBACodec.lazyInstance.value) {
            Command_InitUpload_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                ArtifactKind_UEBACodec.instance.encode(ctx, value.kind, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                Visibility_UEBACodec.instance.encode(ctx, value.visibility, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.expiresInSeconds === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI32(buffer, value.expiresInSeconds);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length)))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.files).length);
                for (const item of value.files) {
                    ManifestEntry_UEBACodec.instance.encode(ctx, item, buffer);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.tags).length);
                for (const item of value.tags) {
                    BinTools.writeString(buffer, item);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.hostname === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.hostname);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.projectPath === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.projectPath);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.name);
            ArtifactKind_UEBACodec.instance.encode(ctx, value.kind, writer);
            Visibility_UEBACodec.instance.encode(ctx, value.visibility, writer);
            if (value.expiresInSeconds === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.expiresInSeconds);
            }
            BinTools.writeI32(writer, Array.from(value.files).length);
            for (const item of value.files) {
                ManifestEntry_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(writer, item);
            }
            if (value.hostname === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.hostname);
            }
            if (value.projectPath === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.projectPath);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== Command_InitUpload_UEBACodec.lazyInstance.value) {
            return Command_InitUpload_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const kind = ArtifactKind_UEBACodec.instance.decode(ctx, reader);
        const visibility = Visibility_UEBACodec.instance.decode(ctx, reader);
        const expiresInSeconds = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const files = Array.from({ length: BinTools.readCount(reader) }, () => ManifestEntry_UEBACodec.instance.decode(ctx, reader));
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const hostname = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const projectPath = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Command_InitUpload(name, kind, visibility, expiresInSeconds, files, tags, hostname, projectPath);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_InitUpload_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_InitUpload_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#InitUpload';
    baboonTypeIdentifier() {
        return Command_InitUpload_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_InitUpload_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_InitUpload_UEBACodec());
    static get instance() {
        return Command_InitUpload_UEBACodec.lazyInstance.value;
    }
}
export class Command_GetArtifact {
    $type = 'manure.api/[manure.api/:#Command]#GetArtifact';
    _artifactId;
    constructor(artifactId) {
        this._artifactId = artifactId;
    }
    get artifactId() {
        return this._artifactId;
    }
    toJSON() {
        return {
            artifactId: this._artifactId
        };
    }
    with(overrides) {
        return new Command_GetArtifact('artifactId' in overrides ? overrides.artifactId : this._artifactId);
    }
    static fromPlain(obj) {
        return new Command_GetArtifact(obj.artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetArtifact.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetArtifact.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetArtifact';
    baboonTypeIdentifier() {
        return Command_GetArtifact.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_GetArtifact.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_GetArtifact.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_GetArtifact.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetArtifact.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_GetArtifact_JsonCodec.instance;
    }
    static binCodec() {
        return Command_GetArtifact_UEBACodec.instance;
    }
}
export class Command_GetArtifact_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_GetArtifact_JsonCodec.lazyInstance.value) {
            return Command_GetArtifact_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
        };
    }
    decode(ctx, json) {
        if (this !== Command_GetArtifact_JsonCodec.lazyInstance.value) {
            return Command_GetArtifact_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_GetArtifact(obj["artifactId"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetArtifact_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetArtifact_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetArtifact';
    baboonTypeIdentifier() {
        return Command_GetArtifact_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetArtifact_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetArtifact_JsonCodec());
    static get instance() {
        return Command_GetArtifact_JsonCodec.lazyInstance.value;
    }
}
export class Command_GetArtifact_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_GetArtifact_UEBACodec.lazyInstance.value) {
            Command_GetArtifact_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_GetArtifact_UEBACodec.lazyInstance.value) {
            return Command_GetArtifact_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetArtifact(artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetArtifact_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetArtifact_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetArtifact';
    baboonTypeIdentifier() {
        return Command_GetArtifact_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetArtifact_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetArtifact_UEBACodec());
    static get instance() {
        return Command_GetArtifact_UEBACodec.lazyInstance.value;
    }
}
export class Command_PatchArtifact {
    $type = 'manure.api/[manure.api/:#Command]#PatchArtifact';
    _artifactId;
    _patch;
    constructor(artifactId, patch) {
        this._artifactId = artifactId;
        this._patch = patch;
    }
    get artifactId() {
        return this._artifactId;
    }
    get patch() {
        return this._patch;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            patch: this._patch
        };
    }
    with(overrides) {
        return new Command_PatchArtifact('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'patch' in overrides ? overrides.patch : this._patch);
    }
    static fromPlain(obj) {
        return new Command_PatchArtifact(obj.artifactId, obj.patch);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_PatchArtifact.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_PatchArtifact.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PatchArtifact';
    baboonTypeIdentifier() {
        return Command_PatchArtifact.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_PatchArtifact.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_PatchArtifact.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_PatchArtifact.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_PatchArtifact.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_PatchArtifact_JsonCodec.instance;
    }
    static binCodec() {
        return Command_PatchArtifact_UEBACodec.instance;
    }
}
export class Command_PatchArtifact_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_PatchArtifact_JsonCodec.lazyInstance.value) {
            return Command_PatchArtifact_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "patch": ArtifactPatch_JsonCodec.instance.encode(BaboonCodecContext.Default, value.patch),
        };
    }
    decode(ctx, json) {
        if (this !== Command_PatchArtifact_JsonCodec.lazyInstance.value) {
            return Command_PatchArtifact_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_PatchArtifact(obj["artifactId"], ArtifactPatch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["patch"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_PatchArtifact_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_PatchArtifact_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PatchArtifact';
    baboonTypeIdentifier() {
        return Command_PatchArtifact_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_PatchArtifact_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_PatchArtifact_JsonCodec());
    static get instance() {
        return Command_PatchArtifact_JsonCodec.lazyInstance.value;
    }
}
export class Command_PatchArtifact_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_PatchArtifact_UEBACodec.lazyInstance.value) {
            Command_PatchArtifact_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                ArtifactPatch_UEBACodec.instance.encode(ctx, value.patch, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
            ArtifactPatch_UEBACodec.instance.encode(ctx, value.patch, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_PatchArtifact_UEBACodec.lazyInstance.value) {
            return Command_PatchArtifact_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const patch = ArtifactPatch_UEBACodec.instance.decode(ctx, reader);
        return new Command_PatchArtifact(artifactId, patch);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_PatchArtifact_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_PatchArtifact_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PatchArtifact';
    baboonTypeIdentifier() {
        return Command_PatchArtifact_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_PatchArtifact_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_PatchArtifact_UEBACodec());
    static get instance() {
        return Command_PatchArtifact_UEBACodec.lazyInstance.value;
    }
}
export class Command_DeleteArtifact {
    $type = 'manure.api/[manure.api/:#Command]#DeleteArtifact';
    _artifactId;
    constructor(artifactId) {
        this._artifactId = artifactId;
    }
    get artifactId() {
        return this._artifactId;
    }
    toJSON() {
        return {
            artifactId: this._artifactId
        };
    }
    with(overrides) {
        return new Command_DeleteArtifact('artifactId' in overrides ? overrides.artifactId : this._artifactId);
    }
    static fromPlain(obj) {
        return new Command_DeleteArtifact(obj.artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_DeleteArtifact.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_DeleteArtifact.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#DeleteArtifact';
    baboonTypeIdentifier() {
        return Command_DeleteArtifact.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_DeleteArtifact.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_DeleteArtifact.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_DeleteArtifact.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_DeleteArtifact.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_DeleteArtifact_JsonCodec.instance;
    }
    static binCodec() {
        return Command_DeleteArtifact_UEBACodec.instance;
    }
}
export class Command_DeleteArtifact_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_DeleteArtifact_JsonCodec.lazyInstance.value) {
            return Command_DeleteArtifact_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
        };
    }
    decode(ctx, json) {
        if (this !== Command_DeleteArtifact_JsonCodec.lazyInstance.value) {
            return Command_DeleteArtifact_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_DeleteArtifact(obj["artifactId"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_DeleteArtifact_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_DeleteArtifact_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#DeleteArtifact';
    baboonTypeIdentifier() {
        return Command_DeleteArtifact_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_DeleteArtifact_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_DeleteArtifact_JsonCodec());
    static get instance() {
        return Command_DeleteArtifact_JsonCodec.lazyInstance.value;
    }
}
export class Command_DeleteArtifact_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_DeleteArtifact_UEBACodec.lazyInstance.value) {
            Command_DeleteArtifact_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_DeleteArtifact_UEBACodec.lazyInstance.value) {
            return Command_DeleteArtifact_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_DeleteArtifact(artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_DeleteArtifact_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_DeleteArtifact_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#DeleteArtifact';
    baboonTypeIdentifier() {
        return Command_DeleteArtifact_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_DeleteArtifact_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_DeleteArtifact_UEBACodec());
    static get instance() {
        return Command_DeleteArtifact_UEBACodec.lazyInstance.value;
    }
}
export class Command_RotateExternalPassword {
    $type = 'manure.api/[manure.api/:#Command]#RotateExternalPassword';
    _artifactId;
    constructor(artifactId) {
        this._artifactId = artifactId;
    }
    get artifactId() {
        return this._artifactId;
    }
    toJSON() {
        return {
            artifactId: this._artifactId
        };
    }
    with(overrides) {
        return new Command_RotateExternalPassword('artifactId' in overrides ? overrides.artifactId : this._artifactId);
    }
    static fromPlain(obj) {
        return new Command_RotateExternalPassword(obj.artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_RotateExternalPassword.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_RotateExternalPassword.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#RotateExternalPassword';
    baboonTypeIdentifier() {
        return Command_RotateExternalPassword.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_RotateExternalPassword.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_RotateExternalPassword.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_RotateExternalPassword.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_RotateExternalPassword.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_RotateExternalPassword_JsonCodec.instance;
    }
    static binCodec() {
        return Command_RotateExternalPassword_UEBACodec.instance;
    }
}
export class Command_RotateExternalPassword_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_RotateExternalPassword_JsonCodec.lazyInstance.value) {
            return Command_RotateExternalPassword_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
        };
    }
    decode(ctx, json) {
        if (this !== Command_RotateExternalPassword_JsonCodec.lazyInstance.value) {
            return Command_RotateExternalPassword_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_RotateExternalPassword(obj["artifactId"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_RotateExternalPassword_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_RotateExternalPassword_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#RotateExternalPassword';
    baboonTypeIdentifier() {
        return Command_RotateExternalPassword_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_RotateExternalPassword_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_RotateExternalPassword_JsonCodec());
    static get instance() {
        return Command_RotateExternalPassword_JsonCodec.lazyInstance.value;
    }
}
export class Command_RotateExternalPassword_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_RotateExternalPassword_UEBACodec.lazyInstance.value) {
            Command_RotateExternalPassword_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_RotateExternalPassword_UEBACodec.lazyInstance.value) {
            return Command_RotateExternalPassword_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_RotateExternalPassword(artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_RotateExternalPassword_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_RotateExternalPassword_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#RotateExternalPassword';
    baboonTypeIdentifier() {
        return Command_RotateExternalPassword_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_RotateExternalPassword_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_RotateExternalPassword_UEBACodec());
    static get instance() {
        return Command_RotateExternalPassword_UEBACodec.lazyInstance.value;
    }
}
export class Command_GetExternalPassword {
    $type = 'manure.api/[manure.api/:#Command]#GetExternalPassword';
    _artifactId;
    constructor(artifactId) {
        this._artifactId = artifactId;
    }
    get artifactId() {
        return this._artifactId;
    }
    toJSON() {
        return {
            artifactId: this._artifactId
        };
    }
    with(overrides) {
        return new Command_GetExternalPassword('artifactId' in overrides ? overrides.artifactId : this._artifactId);
    }
    static fromPlain(obj) {
        return new Command_GetExternalPassword(obj.artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetExternalPassword.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetExternalPassword.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetExternalPassword';
    baboonTypeIdentifier() {
        return Command_GetExternalPassword.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_GetExternalPassword.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_GetExternalPassword.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_GetExternalPassword.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetExternalPassword.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_GetExternalPassword_JsonCodec.instance;
    }
    static binCodec() {
        return Command_GetExternalPassword_UEBACodec.instance;
    }
}
export class Command_GetExternalPassword_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_GetExternalPassword_JsonCodec.lazyInstance.value) {
            return Command_GetExternalPassword_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
        };
    }
    decode(ctx, json) {
        if (this !== Command_GetExternalPassword_JsonCodec.lazyInstance.value) {
            return Command_GetExternalPassword_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_GetExternalPassword(obj["artifactId"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetExternalPassword_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetExternalPassword_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetExternalPassword';
    baboonTypeIdentifier() {
        return Command_GetExternalPassword_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetExternalPassword_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetExternalPassword_JsonCodec());
    static get instance() {
        return Command_GetExternalPassword_JsonCodec.lazyInstance.value;
    }
}
export class Command_GetExternalPassword_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_GetExternalPassword_UEBACodec.lazyInstance.value) {
            Command_GetExternalPassword_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_GetExternalPassword_UEBACodec.lazyInstance.value) {
            return Command_GetExternalPassword_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetExternalPassword(artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetExternalPassword_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetExternalPassword_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetExternalPassword';
    baboonTypeIdentifier() {
        return Command_GetExternalPassword_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetExternalPassword_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetExternalPassword_UEBACodec());
    static get instance() {
        return Command_GetExternalPassword_UEBACodec.lazyInstance.value;
    }
}
export class Command_GetManifest {
    $type = 'manure.api/[manure.api/:#Command]#GetManifest';
    _artifactId;
    constructor(artifactId) {
        this._artifactId = artifactId;
    }
    get artifactId() {
        return this._artifactId;
    }
    toJSON() {
        return {
            artifactId: this._artifactId
        };
    }
    with(overrides) {
        return new Command_GetManifest('artifactId' in overrides ? overrides.artifactId : this._artifactId);
    }
    static fromPlain(obj) {
        return new Command_GetManifest(obj.artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetManifest.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetManifest.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetManifest';
    baboonTypeIdentifier() {
        return Command_GetManifest.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_GetManifest.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_GetManifest.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_GetManifest.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetManifest.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_GetManifest_JsonCodec.instance;
    }
    static binCodec() {
        return Command_GetManifest_UEBACodec.instance;
    }
}
export class Command_GetManifest_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_GetManifest_JsonCodec.lazyInstance.value) {
            return Command_GetManifest_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
        };
    }
    decode(ctx, json) {
        if (this !== Command_GetManifest_JsonCodec.lazyInstance.value) {
            return Command_GetManifest_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_GetManifest(obj["artifactId"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetManifest_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetManifest_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetManifest';
    baboonTypeIdentifier() {
        return Command_GetManifest_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetManifest_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetManifest_JsonCodec());
    static get instance() {
        return Command_GetManifest_JsonCodec.lazyInstance.value;
    }
}
export class Command_GetManifest_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_GetManifest_UEBACodec.lazyInstance.value) {
            Command_GetManifest_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_GetManifest_UEBACodec.lazyInstance.value) {
            return Command_GetManifest_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetManifest(artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetManifest_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetManifest_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetManifest';
    baboonTypeIdentifier() {
        return Command_GetManifest_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetManifest_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetManifest_UEBACodec());
    static get instance() {
        return Command_GetManifest_UEBACodec.lazyInstance.value;
    }
}
export class Command_GetUploadStatus {
    $type = 'manure.api/[manure.api/:#Command]#GetUploadStatus';
    _artifactId;
    constructor(artifactId) {
        this._artifactId = artifactId;
    }
    get artifactId() {
        return this._artifactId;
    }
    toJSON() {
        return {
            artifactId: this._artifactId
        };
    }
    with(overrides) {
        return new Command_GetUploadStatus('artifactId' in overrides ? overrides.artifactId : this._artifactId);
    }
    static fromPlain(obj) {
        return new Command_GetUploadStatus(obj.artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetUploadStatus.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetUploadStatus.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetUploadStatus';
    baboonTypeIdentifier() {
        return Command_GetUploadStatus.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_GetUploadStatus.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_GetUploadStatus.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_GetUploadStatus.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetUploadStatus.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_GetUploadStatus_JsonCodec.instance;
    }
    static binCodec() {
        return Command_GetUploadStatus_UEBACodec.instance;
    }
}
export class Command_GetUploadStatus_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_GetUploadStatus_JsonCodec.lazyInstance.value) {
            return Command_GetUploadStatus_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
        };
    }
    decode(ctx, json) {
        if (this !== Command_GetUploadStatus_JsonCodec.lazyInstance.value) {
            return Command_GetUploadStatus_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_GetUploadStatus(obj["artifactId"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetUploadStatus_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetUploadStatus_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetUploadStatus';
    baboonTypeIdentifier() {
        return Command_GetUploadStatus_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetUploadStatus_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetUploadStatus_JsonCodec());
    static get instance() {
        return Command_GetUploadStatus_JsonCodec.lazyInstance.value;
    }
}
export class Command_GetUploadStatus_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_GetUploadStatus_UEBACodec.lazyInstance.value) {
            Command_GetUploadStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_GetUploadStatus_UEBACodec.lazyInstance.value) {
            return Command_GetUploadStatus_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetUploadStatus(artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetUploadStatus_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetUploadStatus_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetUploadStatus';
    baboonTypeIdentifier() {
        return Command_GetUploadStatus_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetUploadStatus_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetUploadStatus_UEBACodec());
    static get instance() {
        return Command_GetUploadStatus_UEBACodec.lazyInstance.value;
    }
}
export class Command_FinishUpload {
    $type = 'manure.api/[manure.api/:#Command]#FinishUpload';
    _artifactId;
    constructor(artifactId) {
        this._artifactId = artifactId;
    }
    get artifactId() {
        return this._artifactId;
    }
    toJSON() {
        return {
            artifactId: this._artifactId
        };
    }
    with(overrides) {
        return new Command_FinishUpload('artifactId' in overrides ? overrides.artifactId : this._artifactId);
    }
    static fromPlain(obj) {
        return new Command_FinishUpload(obj.artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_FinishUpload.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_FinishUpload.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#FinishUpload';
    baboonTypeIdentifier() {
        return Command_FinishUpload.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_FinishUpload.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_FinishUpload.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_FinishUpload.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_FinishUpload.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_FinishUpload_JsonCodec.instance;
    }
    static binCodec() {
        return Command_FinishUpload_UEBACodec.instance;
    }
}
export class Command_FinishUpload_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_FinishUpload_JsonCodec.lazyInstance.value) {
            return Command_FinishUpload_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
        };
    }
    decode(ctx, json) {
        if (this !== Command_FinishUpload_JsonCodec.lazyInstance.value) {
            return Command_FinishUpload_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_FinishUpload(obj["artifactId"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_FinishUpload_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_FinishUpload_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#FinishUpload';
    baboonTypeIdentifier() {
        return Command_FinishUpload_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_FinishUpload_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_FinishUpload_JsonCodec());
    static get instance() {
        return Command_FinishUpload_JsonCodec.lazyInstance.value;
    }
}
export class Command_FinishUpload_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_FinishUpload_UEBACodec.lazyInstance.value) {
            Command_FinishUpload_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_FinishUpload_UEBACodec.lazyInstance.value) {
            return Command_FinishUpload_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_FinishUpload(artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_FinishUpload_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_FinishUpload_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#FinishUpload';
    baboonTypeIdentifier() {
        return Command_FinishUpload_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_FinishUpload_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_FinishUpload_UEBACodec());
    static get instance() {
        return Command_FinishUpload_UEBACodec.lazyInstance.value;
    }
}
export class Command_CreateGrant {
    $type = 'manure.api/[manure.api/:#Command]#CreateGrant';
    _artifactId;
    constructor(artifactId) {
        this._artifactId = artifactId;
    }
    get artifactId() {
        return this._artifactId;
    }
    toJSON() {
        return {
            artifactId: this._artifactId
        };
    }
    with(overrides) {
        return new Command_CreateGrant('artifactId' in overrides ? overrides.artifactId : this._artifactId);
    }
    static fromPlain(obj) {
        return new Command_CreateGrant(obj.artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_CreateGrant.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_CreateGrant.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#CreateGrant';
    baboonTypeIdentifier() {
        return Command_CreateGrant.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_CreateGrant.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_CreateGrant.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_CreateGrant.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_CreateGrant.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_CreateGrant_JsonCodec.instance;
    }
    static binCodec() {
        return Command_CreateGrant_UEBACodec.instance;
    }
}
export class Command_CreateGrant_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_CreateGrant_JsonCodec.lazyInstance.value) {
            return Command_CreateGrant_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
        };
    }
    decode(ctx, json) {
        if (this !== Command_CreateGrant_JsonCodec.lazyInstance.value) {
            return Command_CreateGrant_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_CreateGrant(obj["artifactId"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_CreateGrant_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_CreateGrant_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#CreateGrant';
    baboonTypeIdentifier() {
        return Command_CreateGrant_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_CreateGrant_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_CreateGrant_JsonCodec());
    static get instance() {
        return Command_CreateGrant_JsonCodec.lazyInstance.value;
    }
}
export class Command_CreateGrant_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_CreateGrant_UEBACodec.lazyInstance.value) {
            Command_CreateGrant_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_CreateGrant_UEBACodec.lazyInstance.value) {
            return Command_CreateGrant_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_CreateGrant(artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_CreateGrant_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_CreateGrant_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#CreateGrant';
    baboonTypeIdentifier() {
        return Command_CreateGrant_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_CreateGrant_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_CreateGrant_UEBACodec());
    static get instance() {
        return Command_CreateGrant_UEBACodec.lazyInstance.value;
    }
}
export class Command_Search {
    $type = 'manure.api/[manure.api/:#Command]#Search';
    _query;
    constructor(query) {
        this._query = query;
    }
    get query() {
        return this._query;
    }
    toJSON() {
        return {
            query: this._query
        };
    }
    with(overrides) {
        return new Command_Search('query' in overrides ? overrides.query : this._query);
    }
    static fromPlain(obj) {
        return new Command_Search(obj.query);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Search.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Search.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Search';
    baboonTypeIdentifier() {
        return Command_Search.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_Search.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_Search.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_Search.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Search.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_Search_JsonCodec.instance;
    }
    static binCodec() {
        return Command_Search_UEBACodec.instance;
    }
}
export class Command_Search_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_Search_JsonCodec.lazyInstance.value) {
            return Command_Search_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "query": SearchQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        };
    }
    decode(ctx, json) {
        if (this !== Command_Search_JsonCodec.lazyInstance.value) {
            return Command_Search_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_Search(SearchQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Search_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Search_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Search';
    baboonTypeIdentifier() {
        return Command_Search_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Search_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Search_JsonCodec());
    static get instance() {
        return Command_Search_JsonCodec.lazyInstance.value;
    }
}
export class Command_Search_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_Search_UEBACodec.lazyInstance.value) {
            Command_Search_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                SearchQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            SearchQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_Search_UEBACodec.lazyInstance.value) {
            return Command_Search_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = SearchQuery_UEBACodec.instance.decode(ctx, reader);
        return new Command_Search(query);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_Search_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_Search_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#Search';
    baboonTypeIdentifier() {
        return Command_Search_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_Search_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_Search_UEBACodec());
    static get instance() {
        return Command_Search_UEBACodec.lazyInstance.value;
    }
}
export class Command_GetValues {
    $type = 'manure.api/[manure.api/:#Command]#GetValues';
    _artifactId;
    constructor(artifactId) {
        this._artifactId = artifactId;
    }
    get artifactId() {
        return this._artifactId;
    }
    toJSON() {
        return {
            artifactId: this._artifactId
        };
    }
    with(overrides) {
        return new Command_GetValues('artifactId' in overrides ? overrides.artifactId : this._artifactId);
    }
    static fromPlain(obj) {
        return new Command_GetValues(obj.artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetValues.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetValues.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetValues';
    baboonTypeIdentifier() {
        return Command_GetValues.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_GetValues.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_GetValues.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_GetValues.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetValues.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_GetValues_JsonCodec.instance;
    }
    static binCodec() {
        return Command_GetValues_UEBACodec.instance;
    }
}
export class Command_GetValues_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_GetValues_JsonCodec.lazyInstance.value) {
            return Command_GetValues_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
        };
    }
    decode(ctx, json) {
        if (this !== Command_GetValues_JsonCodec.lazyInstance.value) {
            return Command_GetValues_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_GetValues(obj["artifactId"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetValues_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetValues_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetValues';
    baboonTypeIdentifier() {
        return Command_GetValues_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetValues_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetValues_JsonCodec());
    static get instance() {
        return Command_GetValues_JsonCodec.lazyInstance.value;
    }
}
export class Command_GetValues_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_GetValues_UEBACodec.lazyInstance.value) {
            Command_GetValues_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_GetValues_UEBACodec.lazyInstance.value) {
            return Command_GetValues_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        return new Command_GetValues(artifactId);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_GetValues_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_GetValues_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#GetValues';
    baboonTypeIdentifier() {
        return Command_GetValues_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_GetValues_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_GetValues_UEBACodec());
    static get instance() {
        return Command_GetValues_UEBACodec.lazyInstance.value;
    }
}
export class Command_PutValues {
    $type = 'manure.api/[manure.api/:#Command]#PutValues';
    _artifactId;
    _change;
    constructor(artifactId, change) {
        this._artifactId = artifactId;
        this._change = change;
    }
    get artifactId() {
        return this._artifactId;
    }
    get change() {
        return this._change;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            change: this._change
        };
    }
    with(overrides) {
        return new Command_PutValues('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'change' in overrides ? overrides.change : this._change);
    }
    static fromPlain(obj) {
        return new Command_PutValues(obj.artifactId, obj.change);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_PutValues.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_PutValues.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PutValues';
    baboonTypeIdentifier() {
        return Command_PutValues.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_PutValues.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_PutValues.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_PutValues.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_PutValues.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_PutValues_JsonCodec.instance;
    }
    static binCodec() {
        return Command_PutValues_UEBACodec.instance;
    }
}
export class Command_PutValues_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_PutValues_JsonCodec.lazyInstance.value) {
            return Command_PutValues_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "change": ValueChange_JsonCodec.instance.encode(BaboonCodecContext.Default, value.change),
        };
    }
    decode(ctx, json) {
        if (this !== Command_PutValues_JsonCodec.lazyInstance.value) {
            return Command_PutValues_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_PutValues(obj["artifactId"], ValueChange_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["change"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_PutValues_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_PutValues_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PutValues';
    baboonTypeIdentifier() {
        return Command_PutValues_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_PutValues_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_PutValues_JsonCodec());
    static get instance() {
        return Command_PutValues_JsonCodec.lazyInstance.value;
    }
}
export class Command_PutValues_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_PutValues_UEBACodec.lazyInstance.value) {
            Command_PutValues_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                ValueChange_UEBACodec.instance.encode(ctx, value.change, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
            ValueChange_UEBACodec.instance.encode(ctx, value.change, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_PutValues_UEBACodec.lazyInstance.value) {
            return Command_PutValues_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const change = ValueChange_UEBACodec.instance.decode(ctx, reader);
        return new Command_PutValues(artifactId, change);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_PutValues_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_PutValues_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#PutValues';
    baboonTypeIdentifier() {
        return Command_PutValues_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_PutValues_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_PutValues_UEBACodec());
    static get instance() {
        return Command_PutValues_UEBACodec.lazyInstance.value;
    }
}
export class Command_SetEditable {
    $type = 'manure.api/[manure.api/:#Command]#SetEditable';
    _artifactId;
    _editable;
    constructor(artifactId, editable) {
        this._artifactId = artifactId;
        this._editable = editable;
    }
    get artifactId() {
        return this._artifactId;
    }
    get editable() {
        return this._editable;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            editable: this._editable
        };
    }
    with(overrides) {
        return new Command_SetEditable('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'editable' in overrides ? overrides.editable : this._editable);
    }
    static fromPlain(obj) {
        return new Command_SetEditable(obj.artifactId, obj.editable);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_SetEditable.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_SetEditable.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#SetEditable';
    baboonTypeIdentifier() {
        return Command_SetEditable.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_SetEditable.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_SetEditable.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_SetEditable.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_SetEditable.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_SetEditable_JsonCodec.instance;
    }
    static binCodec() {
        return Command_SetEditable_UEBACodec.instance;
    }
}
export class Command_SetEditable_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_SetEditable_JsonCodec.lazyInstance.value) {
            return Command_SetEditable_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "editable": value.editable,
        };
    }
    decode(ctx, json) {
        if (this !== Command_SetEditable_JsonCodec.lazyInstance.value) {
            return Command_SetEditable_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_SetEditable(obj["artifactId"], obj["editable"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_SetEditable_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_SetEditable_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#SetEditable';
    baboonTypeIdentifier() {
        return Command_SetEditable_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_SetEditable_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_SetEditable_JsonCodec());
    static get instance() {
        return Command_SetEditable_JsonCodec.lazyInstance.value;
    }
}
export class Command_SetEditable_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_SetEditable_UEBACodec.lazyInstance.value) {
            Command_SetEditable_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                BinTools.writeBool(buffer, value.editable);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
            BinTools.writeBool(writer, value.editable);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_SetEditable_UEBACodec.lazyInstance.value) {
            return Command_SetEditable_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const editable = BinTools.readBool(reader);
        return new Command_SetEditable(artifactId, editable);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_SetEditable_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_SetEditable_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#SetEditable';
    baboonTypeIdentifier() {
        return Command_SetEditable_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_SetEditable_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_SetEditable_UEBACodec());
    static get instance() {
        return Command_SetEditable_UEBACodec.lazyInstance.value;
    }
}
export class Command_ListEdits {
    $type = 'manure.api/[manure.api/:#Command]#ListEdits';
    _artifactId;
    _before;
    _limit;
    constructor(artifactId, before, limit) {
        this._artifactId = artifactId;
        this._before = before;
        this._limit = limit;
    }
    get artifactId() {
        return this._artifactId;
    }
    get before() {
        return this._before;
    }
    get limit() {
        return this._limit;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            before: this._before !== undefined ? this._before : undefined,
            limit: this._limit
        };
    }
    with(overrides) {
        return new Command_ListEdits('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'before' in overrides ? overrides.before : this._before, 'limit' in overrides ? overrides.limit : this._limit);
    }
    static fromPlain(obj) {
        return new Command_ListEdits(obj.artifactId, obj.before, obj.limit);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_ListEdits.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_ListEdits.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListEdits';
    baboonTypeIdentifier() {
        return Command_ListEdits.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Command_ListEdits.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Command_ListEdits.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Command_ListEdits.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_ListEdits.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Command_ListEdits_JsonCodec.instance;
    }
    static binCodec() {
        return Command_ListEdits_UEBACodec.instance;
    }
}
export class Command_ListEdits_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_ListEdits_JsonCodec.lazyInstance.value) {
            return Command_ListEdits_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "before": value.before === undefined ? null : value.before.toString(),
            "limit": value.limit,
        };
    }
    decode(ctx, json) {
        if (this !== Command_ListEdits_JsonCodec.lazyInstance.value) {
            return Command_ListEdits_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Command_ListEdits(obj["artifactId"], obj["before"] === undefined || obj["before"] === null ? undefined : obj["before"] === undefined || obj["before"] === null ? undefined : BaboonJsonDecode.i64(obj["before"]), BaboonJsonDecode.i32(obj["limit"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_ListEdits_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_ListEdits_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListEdits';
    baboonTypeIdentifier() {
        return Command_ListEdits_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_ListEdits_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_ListEdits_JsonCodec());
    static get instance() {
        return Command_ListEdits_JsonCodec.lazyInstance.value;
    }
}
export class Command_ListEdits_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_ListEdits_UEBACodec.lazyInstance.value) {
            Command_ListEdits_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.before === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, value.before);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length)))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
            if (value.before === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.before);
            }
            BinTools.writeI32(writer, value.limit);
        }
    }
    decode(ctx, reader) {
        if (this !== Command_ListEdits_UEBACodec.lazyInstance.value) {
            return Command_ListEdits_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const before = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const limit = BinTools.readI32(reader);
        return new Command_ListEdits(artifactId, before, limit);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_ListEdits_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_ListEdits_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Command]#ListEdits';
    baboonTypeIdentifier() {
        return Command_ListEdits_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_ListEdits_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_ListEdits_UEBACodec());
    static get instance() {
        return Command_ListEdits_UEBACodec.lazyInstance.value;
    }
}
export class Command_JsonCodec {
    encode(ctx, value) {
        if (this !== Command_JsonCodec.lazyInstance.value) {
            return Command_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        if (value instanceof Command_Version) {
            return { "Version": Command_Version_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_GetCapabilities) {
            return { "GetCapabilities": Command_GetCapabilities_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_Login) {
            return { "Login": Command_Login_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_Logout) {
            return { "Logout": Command_Logout_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_Whoami) {
            return { "Whoami": Command_Whoami_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_ListArtifacts) {
            return { "ListArtifacts": Command_ListArtifacts_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_InitUpload) {
            return { "InitUpload": Command_InitUpload_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_GetArtifact) {
            return { "GetArtifact": Command_GetArtifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_PatchArtifact) {
            return { "PatchArtifact": Command_PatchArtifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_DeleteArtifact) {
            return { "DeleteArtifact": Command_DeleteArtifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_RotateExternalPassword) {
            return { "RotateExternalPassword": Command_RotateExternalPassword_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_GetExternalPassword) {
            return { "GetExternalPassword": Command_GetExternalPassword_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_GetManifest) {
            return { "GetManifest": Command_GetManifest_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_GetUploadStatus) {
            return { "GetUploadStatus": Command_GetUploadStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_FinishUpload) {
            return { "FinishUpload": Command_FinishUpload_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_CreateGrant) {
            return { "CreateGrant": Command_CreateGrant_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_Search) {
            return { "Search": Command_Search_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_GetValues) {
            return { "GetValues": Command_GetValues_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_PutValues) {
            return { "PutValues": Command_PutValues_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_SetEditable) {
            return { "SetEditable": Command_SetEditable_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Command_ListEdits) {
            return { "ListEdits": Command_ListEdits_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        throw new Error("Unhandled ADT branch: " + value.constructor?.name);
    }
    decode(ctx, json) {
        if (this !== Command_JsonCodec.lazyInstance.value) {
            return Command_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Version": return Command_Version_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "GetCapabilities": return Command_GetCapabilities_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Login": return Command_Login_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Logout": return Command_Logout_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Whoami": return Command_Whoami_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "ListArtifacts": return Command_ListArtifacts_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "InitUpload": return Command_InitUpload_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "GetArtifact": return Command_GetArtifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "PatchArtifact": return Command_PatchArtifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "DeleteArtifact": return Command_DeleteArtifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "RotateExternalPassword": return Command_RotateExternalPassword_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "GetExternalPassword": return Command_GetExternalPassword_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "GetManifest": return Command_GetManifest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "GetUploadStatus": return Command_GetUploadStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "FinishUpload": return Command_FinishUpload_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "CreateGrant": return Command_CreateGrant_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Search": return Command_Search_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "GetValues": return Command_GetValues_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "PutValues": return Command_PutValues_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "SetEditable": return Command_SetEditable_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "ListEdits": return Command_ListEdits_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Command';
    baboonTypeIdentifier() {
        return Command_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_JsonCodec());
    static get instance() {
        return Command_JsonCodec.lazyInstance.value;
    }
}
export class Command_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Command_UEBACodec.lazyInstance.value) {
            Command_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_Version) {
            BinTools.writeByte(writer, 0);
            Command_Version_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_GetCapabilities) {
            BinTools.writeByte(writer, 1);
            Command_GetCapabilities_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_Login) {
            BinTools.writeByte(writer, 2);
            Command_Login_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_Logout) {
            BinTools.writeByte(writer, 3);
            Command_Logout_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_Whoami) {
            BinTools.writeByte(writer, 4);
            Command_Whoami_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_ListArtifacts) {
            BinTools.writeByte(writer, 5);
            Command_ListArtifacts_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_InitUpload) {
            BinTools.writeByte(writer, 6);
            Command_InitUpload_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_GetArtifact) {
            BinTools.writeByte(writer, 7);
            Command_GetArtifact_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_PatchArtifact) {
            BinTools.writeByte(writer, 8);
            Command_PatchArtifact_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_DeleteArtifact) {
            BinTools.writeByte(writer, 9);
            Command_DeleteArtifact_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_RotateExternalPassword) {
            BinTools.writeByte(writer, 10);
            Command_RotateExternalPassword_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_GetExternalPassword) {
            BinTools.writeByte(writer, 11);
            Command_GetExternalPassword_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_GetManifest) {
            BinTools.writeByte(writer, 12);
            Command_GetManifest_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_GetUploadStatus) {
            BinTools.writeByte(writer, 13);
            Command_GetUploadStatus_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_FinishUpload) {
            BinTools.writeByte(writer, 14);
            Command_FinishUpload_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_CreateGrant) {
            BinTools.writeByte(writer, 15);
            Command_CreateGrant_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_Search) {
            BinTools.writeByte(writer, 16);
            Command_Search_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_GetValues) {
            BinTools.writeByte(writer, 17);
            Command_GetValues_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_PutValues) {
            BinTools.writeByte(writer, 18);
            Command_PutValues_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_SetEditable) {
            BinTools.writeByte(writer, 19);
            Command_SetEditable_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Command_ListEdits) {
            BinTools.writeByte(writer, 20);
            Command_ListEdits_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        throw new Error("Unhandled ADT branch: " + value.constructor?.name);
    }
    decode(ctx, reader) {
        if (this !== Command_UEBACodec.lazyInstance.value) {
            return Command_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Command_Version_UEBACodec.instance.decode(ctx, reader);
            case 1: return Command_GetCapabilities_UEBACodec.instance.decode(ctx, reader);
            case 2: return Command_Login_UEBACodec.instance.decode(ctx, reader);
            case 3: return Command_Logout_UEBACodec.instance.decode(ctx, reader);
            case 4: return Command_Whoami_UEBACodec.instance.decode(ctx, reader);
            case 5: return Command_ListArtifacts_UEBACodec.instance.decode(ctx, reader);
            case 6: return Command_InitUpload_UEBACodec.instance.decode(ctx, reader);
            case 7: return Command_GetArtifact_UEBACodec.instance.decode(ctx, reader);
            case 8: return Command_PatchArtifact_UEBACodec.instance.decode(ctx, reader);
            case 9: return Command_DeleteArtifact_UEBACodec.instance.decode(ctx, reader);
            case 10: return Command_RotateExternalPassword_UEBACodec.instance.decode(ctx, reader);
            case 11: return Command_GetExternalPassword_UEBACodec.instance.decode(ctx, reader);
            case 12: return Command_GetManifest_UEBACodec.instance.decode(ctx, reader);
            case 13: return Command_GetUploadStatus_UEBACodec.instance.decode(ctx, reader);
            case 14: return Command_FinishUpload_UEBACodec.instance.decode(ctx, reader);
            case 15: return Command_CreateGrant_UEBACodec.instance.decode(ctx, reader);
            case 16: return Command_Search_UEBACodec.instance.decode(ctx, reader);
            case 17: return Command_GetValues_UEBACodec.instance.decode(ctx, reader);
            case 18: return Command_PutValues_UEBACodec.instance.decode(ctx, reader);
            case 19: return Command_SetEditable_UEBACodec.instance.decode(ctx, reader);
            case 20: return Command_ListEdits_UEBACodec.instance.decode(ctx, reader);
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Command_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Command_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Command';
    baboonTypeIdentifier() {
        return Command_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Command';
    baboonAdtTypeIdentifier() {
        return Command_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Command_UEBACodec());
    static get instance() {
        return Command_UEBACodec.lazyInstance.value;
    }
}
