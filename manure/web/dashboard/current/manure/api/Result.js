import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { Artifact_JsonCodec, Artifact_UEBACodec } from './Artifact.js';
import { ArtifactState_JsonCodec, ArtifactState_UEBACodec } from './ArtifactState.js';
import { ArtifactValues_JsonCodec, ArtifactValues_UEBACodec } from './ArtifactValues.js';
import { Capabilities_JsonCodec, Capabilities_UEBACodec } from './Capabilities.js';
import { CataloguePage_JsonCodec, CataloguePage_UEBACodec } from './CataloguePage.js';
import { EditPage_JsonCodec, EditPage_UEBACodec } from './EditPage.js';
import { Failure_JsonCodec, Failure_UEBACodec } from './Failure.js';
import { Manifest_JsonCodec, Manifest_UEBACodec } from './Manifest.js';
import { Principal_JsonCodec, Principal_UEBACodec } from './Principal.js';
import { SearchPage_JsonCodec, SearchPage_UEBACodec } from './SearchPage.js';
import { UploadStatus_JsonCodec, UploadStatus_UEBACodec } from './UploadStatus.js';
import { VersionInfo_JsonCodec, VersionInfo_UEBACodec } from './VersionInfo.js';
export const Result = {
    BaboonDomainVersion: '1.0.0',
    BaboonDomainIdentifier: 'manure.api',
    BaboonTypeIdentifier: 'manure.api/:#Result',
    BaboonSameInVersions: ["1.0.0"],
    BaboonForwardReadable: { "1.0.0": "identical" },
    BaboonMinReaderVersions: { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" },
    BaboonAdtTypeIdentifier: 'manure.api/:#Result',
    jsonCodec() {
        return Result_JsonCodec.instance;
    },
    binCodec() {
        return Result_UEBACodec.instance;
    }
};
export class Result_Version {
    $type = 'manure.api/[manure.api/:#Result]#Version';
    _versions;
    constructor(versions) {
        this._versions = versions;
    }
    get versions() {
        return this._versions;
    }
    toJSON() {
        return {
            versions: this._versions
        };
    }
    with(overrides) {
        return new Result_Version('versions' in overrides ? overrides.versions : this._versions);
    }
    static fromPlain(obj) {
        return new Result_Version(obj.versions);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Version.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Version.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Version';
    baboonTypeIdentifier() {
        return Result_Version.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_Version.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_Version.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_Version.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Version.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_Version_JsonCodec.instance;
    }
    static binCodec() {
        return Result_Version_UEBACodec.instance;
    }
}
export class Result_Version_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_Version_JsonCodec.lazyInstance.value) {
            return Result_Version_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "versions": VersionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.versions),
        };
    }
    decode(ctx, json) {
        if (this !== Result_Version_JsonCodec.lazyInstance.value) {
            return Result_Version_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_Version(VersionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["versions"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Version_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Version_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Version';
    baboonTypeIdentifier() {
        return Result_Version_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Version_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Version_JsonCodec());
    static get instance() {
        return Result_Version_JsonCodec.lazyInstance.value;
    }
}
export class Result_Version_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_Version_UEBACodec.lazyInstance.value) {
            Result_Version_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                VersionInfo_UEBACodec.instance.encode(ctx, value.versions, buffer);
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
            VersionInfo_UEBACodec.instance.encode(ctx, value.versions, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_Version_UEBACodec.lazyInstance.value) {
            return Result_Version_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const versions = VersionInfo_UEBACodec.instance.decode(ctx, reader);
        return new Result_Version(versions);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Version_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Version_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Version';
    baboonTypeIdentifier() {
        return Result_Version_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Version_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Version_UEBACodec());
    static get instance() {
        return Result_Version_UEBACodec.lazyInstance.value;
    }
}
export class Result_CapabilityInfo {
    $type = 'manure.api/[manure.api/:#Result]#CapabilityInfo';
    _capabilities;
    constructor(capabilities) {
        this._capabilities = capabilities;
    }
    get capabilities() {
        return this._capabilities;
    }
    toJSON() {
        return {
            capabilities: this._capabilities
        };
    }
    with(overrides) {
        return new Result_CapabilityInfo('capabilities' in overrides ? overrides.capabilities : this._capabilities);
    }
    static fromPlain(obj) {
        return new Result_CapabilityInfo(obj.capabilities);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_CapabilityInfo.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_CapabilityInfo.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#CapabilityInfo';
    baboonTypeIdentifier() {
        return Result_CapabilityInfo.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_CapabilityInfo.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_CapabilityInfo.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_CapabilityInfo.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_CapabilityInfo.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_CapabilityInfo_JsonCodec.instance;
    }
    static binCodec() {
        return Result_CapabilityInfo_UEBACodec.instance;
    }
}
export class Result_CapabilityInfo_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_CapabilityInfo_JsonCodec.lazyInstance.value) {
            return Result_CapabilityInfo_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "capabilities": Capabilities_JsonCodec.instance.encode(BaboonCodecContext.Default, value.capabilities),
        };
    }
    decode(ctx, json) {
        if (this !== Result_CapabilityInfo_JsonCodec.lazyInstance.value) {
            return Result_CapabilityInfo_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_CapabilityInfo(Capabilities_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["capabilities"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_CapabilityInfo_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_CapabilityInfo_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#CapabilityInfo';
    baboonTypeIdentifier() {
        return Result_CapabilityInfo_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_CapabilityInfo_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_CapabilityInfo_JsonCodec());
    static get instance() {
        return Result_CapabilityInfo_JsonCodec.lazyInstance.value;
    }
}
export class Result_CapabilityInfo_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_CapabilityInfo_UEBACodec.lazyInstance.value) {
            Result_CapabilityInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                Capabilities_UEBACodec.instance.encode(ctx, value.capabilities, buffer);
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
            Capabilities_UEBACodec.instance.encode(ctx, value.capabilities, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_CapabilityInfo_UEBACodec.lazyInstance.value) {
            return Result_CapabilityInfo_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const capabilities = Capabilities_UEBACodec.instance.decode(ctx, reader);
        return new Result_CapabilityInfo(capabilities);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_CapabilityInfo_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_CapabilityInfo_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#CapabilityInfo';
    baboonTypeIdentifier() {
        return Result_CapabilityInfo_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_CapabilityInfo_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_CapabilityInfo_UEBACodec());
    static get instance() {
        return Result_CapabilityInfo_UEBACodec.lazyInstance.value;
    }
}
export class Result_Identity {
    $type = 'manure.api/[manure.api/:#Result]#Identity';
    _principal;
    constructor(principal) {
        this._principal = principal;
    }
    get principal() {
        return this._principal;
    }
    toJSON() {
        return {
            principal: this._principal
        };
    }
    with(overrides) {
        return new Result_Identity('principal' in overrides ? overrides.principal : this._principal);
    }
    static fromPlain(obj) {
        return new Result_Identity(obj.principal);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Identity.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Identity.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Identity';
    baboonTypeIdentifier() {
        return Result_Identity.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_Identity.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_Identity.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_Identity.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Identity.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_Identity_JsonCodec.instance;
    }
    static binCodec() {
        return Result_Identity_UEBACodec.instance;
    }
}
export class Result_Identity_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_Identity_JsonCodec.lazyInstance.value) {
            return Result_Identity_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "principal": Principal_JsonCodec.instance.encode(BaboonCodecContext.Default, value.principal),
        };
    }
    decode(ctx, json) {
        if (this !== Result_Identity_JsonCodec.lazyInstance.value) {
            return Result_Identity_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_Identity(Principal_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["principal"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Identity_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Identity_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Identity';
    baboonTypeIdentifier() {
        return Result_Identity_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Identity_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Identity_JsonCodec());
    static get instance() {
        return Result_Identity_JsonCodec.lazyInstance.value;
    }
}
export class Result_Identity_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_Identity_UEBACodec.lazyInstance.value) {
            Result_Identity_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                Principal_UEBACodec.instance.encode(ctx, value.principal, buffer);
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
            Principal_UEBACodec.instance.encode(ctx, value.principal, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_Identity_UEBACodec.lazyInstance.value) {
            return Result_Identity_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const principal = Principal_UEBACodec.instance.decode(ctx, reader);
        return new Result_Identity(principal);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Identity_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Identity_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Identity';
    baboonTypeIdentifier() {
        return Result_Identity_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Identity_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Identity_UEBACodec());
    static get instance() {
        return Result_Identity_UEBACodec.lazyInstance.value;
    }
}
export class Result_Ok {
    $type = 'manure.api/[manure.api/:#Result]#Ok';
    constructor() {
    }
    toJSON() {
        return {};
    }
    with(overrides) {
        return new Result_Ok();
    }
    static fromPlain(obj) {
        return new Result_Ok();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Ok.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Ok.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Ok';
    baboonTypeIdentifier() {
        return Result_Ok.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_Ok.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_Ok.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_Ok.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Ok.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_Ok_JsonCodec.instance;
    }
    static binCodec() {
        return Result_Ok_UEBACodec.instance;
    }
}
export class Result_Ok_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_Ok_JsonCodec.lazyInstance.value) {
            return Result_Ok_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {};
    }
    decode(ctx, json) {
        if (this !== Result_Ok_JsonCodec.lazyInstance.value) {
            return Result_Ok_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_Ok();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Ok_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Ok_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Ok';
    baboonTypeIdentifier() {
        return Result_Ok_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Ok_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Ok_JsonCodec());
    static get instance() {
        return Result_Ok_JsonCodec.lazyInstance.value;
    }
}
export class Result_Ok_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_Ok_UEBACodec.lazyInstance.value) {
            Result_Ok_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
        if (this !== Result_Ok_UEBACodec.lazyInstance.value) {
            return Result_Ok_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        return new Result_Ok();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Ok_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Ok_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Ok';
    baboonTypeIdentifier() {
        return Result_Ok_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Ok_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Ok_UEBACodec());
    static get instance() {
        return Result_Ok_UEBACodec.lazyInstance.value;
    }
}
export class Result_Catalogue {
    $type = 'manure.api/[manure.api/:#Result]#Catalogue';
    _page;
    constructor(page) {
        this._page = page;
    }
    get page() {
        return this._page;
    }
    toJSON() {
        return {
            page: this._page
        };
    }
    with(overrides) {
        return new Result_Catalogue('page' in overrides ? overrides.page : this._page);
    }
    static fromPlain(obj) {
        return new Result_Catalogue(obj.page);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Catalogue.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Catalogue.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Catalogue';
    baboonTypeIdentifier() {
        return Result_Catalogue.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_Catalogue.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_Catalogue.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_Catalogue.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Catalogue.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_Catalogue_JsonCodec.instance;
    }
    static binCodec() {
        return Result_Catalogue_UEBACodec.instance;
    }
}
export class Result_Catalogue_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_Catalogue_JsonCodec.lazyInstance.value) {
            return Result_Catalogue_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "page": CataloguePage_JsonCodec.instance.encode(BaboonCodecContext.Default, value.page),
        };
    }
    decode(ctx, json) {
        if (this !== Result_Catalogue_JsonCodec.lazyInstance.value) {
            return Result_Catalogue_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_Catalogue(CataloguePage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["page"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Catalogue_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Catalogue_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Catalogue';
    baboonTypeIdentifier() {
        return Result_Catalogue_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Catalogue_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Catalogue_JsonCodec());
    static get instance() {
        return Result_Catalogue_JsonCodec.lazyInstance.value;
    }
}
export class Result_Catalogue_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_Catalogue_UEBACodec.lazyInstance.value) {
            Result_Catalogue_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                CataloguePage_UEBACodec.instance.encode(ctx, value.page, buffer);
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
            CataloguePage_UEBACodec.instance.encode(ctx, value.page, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_Catalogue_UEBACodec.lazyInstance.value) {
            return Result_Catalogue_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const page = CataloguePage_UEBACodec.instance.decode(ctx, reader);
        return new Result_Catalogue(page);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Catalogue_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Catalogue_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Catalogue';
    baboonTypeIdentifier() {
        return Result_Catalogue_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Catalogue_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Catalogue_UEBACodec());
    static get instance() {
        return Result_Catalogue_UEBACodec.lazyInstance.value;
    }
}
export class Result_UploadInitialized {
    $type = 'manure.api/[manure.api/:#Result]#UploadInitialized';
    _artifactId;
    _chunkBytes;
    _contentUrl;
    _externalPassword;
    constructor(artifactId, chunkBytes, contentUrl, externalPassword) {
        this._artifactId = artifactId;
        this._chunkBytes = chunkBytes;
        this._contentUrl = contentUrl;
        this._externalPassword = externalPassword;
    }
    get artifactId() {
        return this._artifactId;
    }
    get chunkBytes() {
        return this._chunkBytes;
    }
    get contentUrl() {
        return this._contentUrl;
    }
    get externalPassword() {
        return this._externalPassword;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            chunkBytes: this._chunkBytes,
            contentUrl: this._contentUrl,
            externalPassword: this._externalPassword !== undefined ? this._externalPassword : undefined
        };
    }
    with(overrides) {
        return new Result_UploadInitialized('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'chunkBytes' in overrides ? overrides.chunkBytes : this._chunkBytes, 'contentUrl' in overrides ? overrides.contentUrl : this._contentUrl, 'externalPassword' in overrides ? overrides.externalPassword : this._externalPassword);
    }
    static fromPlain(obj) {
        return new Result_UploadInitialized(obj.artifactId, obj.chunkBytes, obj.contentUrl, obj.externalPassword);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UploadInitialized.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UploadInitialized.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#UploadInitialized';
    baboonTypeIdentifier() {
        return Result_UploadInitialized.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_UploadInitialized.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_UploadInitialized.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_UploadInitialized.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UploadInitialized.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_UploadInitialized_JsonCodec.instance;
    }
    static binCodec() {
        return Result_UploadInitialized_UEBACodec.instance;
    }
}
export class Result_UploadInitialized_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_UploadInitialized_JsonCodec.lazyInstance.value) {
            return Result_UploadInitialized_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "chunkBytes": value.chunkBytes,
            "contentUrl": value.contentUrl,
            "externalPassword": value.externalPassword === undefined ? null : value.externalPassword,
        };
    }
    decode(ctx, json) {
        if (this !== Result_UploadInitialized_JsonCodec.lazyInstance.value) {
            return Result_UploadInitialized_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_UploadInitialized(obj["artifactId"], BaboonJsonDecode.i32(obj["chunkBytes"]), obj["contentUrl"], obj["externalPassword"] === undefined || obj["externalPassword"] === null ? undefined : obj["externalPassword"] === undefined || obj["externalPassword"] === null ? undefined : obj["externalPassword"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UploadInitialized_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UploadInitialized_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#UploadInitialized';
    baboonTypeIdentifier() {
        return Result_UploadInitialized_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UploadInitialized_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_UploadInitialized_JsonCodec());
    static get instance() {
        return Result_UploadInitialized_JsonCodec.lazyInstance.value;
    }
}
export class Result_UploadInitialized_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_UploadInitialized_UEBACodec.lazyInstance.value) {
            Result_UploadInitialized_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeI32(buffer, value.chunkBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.contentUrl);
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
                if (value.externalPassword === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.externalPassword);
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
            BinTools.writeString(writer, value.artifactId);
            BinTools.writeI32(writer, value.chunkBytes);
            BinTools.writeString(writer, value.contentUrl);
            if (value.externalPassword === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.externalPassword);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== Result_UploadInitialized_UEBACodec.lazyInstance.value) {
            return Result_UploadInitialized_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const chunkBytes = BinTools.readI32(reader);
        const contentUrl = BinTools.readString(reader);
        const externalPassword = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Result_UploadInitialized(artifactId, chunkBytes, contentUrl, externalPassword);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UploadInitialized_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UploadInitialized_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#UploadInitialized';
    baboonTypeIdentifier() {
        return Result_UploadInitialized_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UploadInitialized_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_UploadInitialized_UEBACodec());
    static get instance() {
        return Result_UploadInitialized_UEBACodec.lazyInstance.value;
    }
}
export class Result_ArtifactInfo {
    $type = 'manure.api/[manure.api/:#Result]#ArtifactInfo';
    _artifact;
    constructor(artifact) {
        this._artifact = artifact;
    }
    get artifact() {
        return this._artifact;
    }
    toJSON() {
        return {
            artifact: this._artifact
        };
    }
    with(overrides) {
        return new Result_ArtifactInfo('artifact' in overrides ? overrides.artifact : this._artifact);
    }
    static fromPlain(obj) {
        return new Result_ArtifactInfo(obj.artifact);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ArtifactInfo.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ArtifactInfo.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ArtifactInfo';
    baboonTypeIdentifier() {
        return Result_ArtifactInfo.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_ArtifactInfo.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_ArtifactInfo.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_ArtifactInfo.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ArtifactInfo.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_ArtifactInfo_JsonCodec.instance;
    }
    static binCodec() {
        return Result_ArtifactInfo_UEBACodec.instance;
    }
}
export class Result_ArtifactInfo_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_ArtifactInfo_JsonCodec.lazyInstance.value) {
            return Result_ArtifactInfo_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifact": Artifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value.artifact),
        };
    }
    decode(ctx, json) {
        if (this !== Result_ArtifactInfo_JsonCodec.lazyInstance.value) {
            return Result_ArtifactInfo_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_ArtifactInfo(Artifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["artifact"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ArtifactInfo_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ArtifactInfo_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ArtifactInfo';
    baboonTypeIdentifier() {
        return Result_ArtifactInfo_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ArtifactInfo_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ArtifactInfo_JsonCodec());
    static get instance() {
        return Result_ArtifactInfo_JsonCodec.lazyInstance.value;
    }
}
export class Result_ArtifactInfo_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_ArtifactInfo_UEBACodec.lazyInstance.value) {
            Result_ArtifactInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                Artifact_UEBACodec.instance.encode(ctx, value.artifact, buffer);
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
            Artifact_UEBACodec.instance.encode(ctx, value.artifact, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_ArtifactInfo_UEBACodec.lazyInstance.value) {
            return Result_ArtifactInfo_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifact = Artifact_UEBACodec.instance.decode(ctx, reader);
        return new Result_ArtifactInfo(artifact);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ArtifactInfo_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ArtifactInfo_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ArtifactInfo';
    baboonTypeIdentifier() {
        return Result_ArtifactInfo_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ArtifactInfo_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ArtifactInfo_UEBACodec());
    static get instance() {
        return Result_ArtifactInfo_UEBACodec.lazyInstance.value;
    }
}
export class Result_ArtifactPatched {
    $type = 'manure.api/[manure.api/:#Result]#ArtifactPatched';
    _artifact;
    _externalPassword;
    constructor(artifact, externalPassword) {
        this._artifact = artifact;
        this._externalPassword = externalPassword;
    }
    get artifact() {
        return this._artifact;
    }
    get externalPassword() {
        return this._externalPassword;
    }
    toJSON() {
        return {
            artifact: this._artifact,
            externalPassword: this._externalPassword !== undefined ? this._externalPassword : undefined
        };
    }
    with(overrides) {
        return new Result_ArtifactPatched('artifact' in overrides ? overrides.artifact : this._artifact, 'externalPassword' in overrides ? overrides.externalPassword : this._externalPassword);
    }
    static fromPlain(obj) {
        return new Result_ArtifactPatched(obj.artifact, obj.externalPassword);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ArtifactPatched.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ArtifactPatched.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ArtifactPatched';
    baboonTypeIdentifier() {
        return Result_ArtifactPatched.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_ArtifactPatched.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_ArtifactPatched.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_ArtifactPatched.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ArtifactPatched.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_ArtifactPatched_JsonCodec.instance;
    }
    static binCodec() {
        return Result_ArtifactPatched_UEBACodec.instance;
    }
}
export class Result_ArtifactPatched_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_ArtifactPatched_JsonCodec.lazyInstance.value) {
            return Result_ArtifactPatched_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifact": Artifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value.artifact),
            "externalPassword": value.externalPassword === undefined ? null : value.externalPassword,
        };
    }
    decode(ctx, json) {
        if (this !== Result_ArtifactPatched_JsonCodec.lazyInstance.value) {
            return Result_ArtifactPatched_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_ArtifactPatched(Artifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["artifact"]), obj["externalPassword"] === undefined || obj["externalPassword"] === null ? undefined : obj["externalPassword"] === undefined || obj["externalPassword"] === null ? undefined : obj["externalPassword"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ArtifactPatched_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ArtifactPatched_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ArtifactPatched';
    baboonTypeIdentifier() {
        return Result_ArtifactPatched_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ArtifactPatched_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ArtifactPatched_JsonCodec());
    static get instance() {
        return Result_ArtifactPatched_JsonCodec.lazyInstance.value;
    }
}
export class Result_ArtifactPatched_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_ArtifactPatched_UEBACodec.lazyInstance.value) {
            Result_ArtifactPatched_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                Artifact_UEBACodec.instance.encode(ctx, value.artifact, buffer);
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
                if (value.externalPassword === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.externalPassword);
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
            Artifact_UEBACodec.instance.encode(ctx, value.artifact, writer);
            if (value.externalPassword === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.externalPassword);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== Result_ArtifactPatched_UEBACodec.lazyInstance.value) {
            return Result_ArtifactPatched_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifact = Artifact_UEBACodec.instance.decode(ctx, reader);
        const externalPassword = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Result_ArtifactPatched(artifact, externalPassword);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ArtifactPatched_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ArtifactPatched_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ArtifactPatched';
    baboonTypeIdentifier() {
        return Result_ArtifactPatched_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ArtifactPatched_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ArtifactPatched_UEBACodec());
    static get instance() {
        return Result_ArtifactPatched_UEBACodec.lazyInstance.value;
    }
}
export class Result_PasswordRotated {
    $type = 'manure.api/[manure.api/:#Result]#PasswordRotated';
    _externalPassword;
    constructor(externalPassword) {
        this._externalPassword = externalPassword;
    }
    get externalPassword() {
        return this._externalPassword;
    }
    toJSON() {
        return {
            externalPassword: this._externalPassword
        };
    }
    with(overrides) {
        return new Result_PasswordRotated('externalPassword' in overrides ? overrides.externalPassword : this._externalPassword);
    }
    static fromPlain(obj) {
        return new Result_PasswordRotated(obj.externalPassword);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_PasswordRotated.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_PasswordRotated.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#PasswordRotated';
    baboonTypeIdentifier() {
        return Result_PasswordRotated.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_PasswordRotated.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_PasswordRotated.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_PasswordRotated.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_PasswordRotated.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_PasswordRotated_JsonCodec.instance;
    }
    static binCodec() {
        return Result_PasswordRotated_UEBACodec.instance;
    }
}
export class Result_PasswordRotated_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_PasswordRotated_JsonCodec.lazyInstance.value) {
            return Result_PasswordRotated_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "externalPassword": value.externalPassword,
        };
    }
    decode(ctx, json) {
        if (this !== Result_PasswordRotated_JsonCodec.lazyInstance.value) {
            return Result_PasswordRotated_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_PasswordRotated(obj["externalPassword"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_PasswordRotated_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_PasswordRotated_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#PasswordRotated';
    baboonTypeIdentifier() {
        return Result_PasswordRotated_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_PasswordRotated_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_PasswordRotated_JsonCodec());
    static get instance() {
        return Result_PasswordRotated_JsonCodec.lazyInstance.value;
    }
}
export class Result_PasswordRotated_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_PasswordRotated_UEBACodec.lazyInstance.value) {
            Result_PasswordRotated_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeString(buffer, value.externalPassword);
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
            BinTools.writeString(writer, value.externalPassword);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_PasswordRotated_UEBACodec.lazyInstance.value) {
            return Result_PasswordRotated_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const externalPassword = BinTools.readString(reader);
        return new Result_PasswordRotated(externalPassword);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_PasswordRotated_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_PasswordRotated_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#PasswordRotated';
    baboonTypeIdentifier() {
        return Result_PasswordRotated_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_PasswordRotated_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_PasswordRotated_UEBACodec());
    static get instance() {
        return Result_PasswordRotated_UEBACodec.lazyInstance.value;
    }
}
export class Result_ExternalPasswordRetrieved {
    $type = 'manure.api/[manure.api/:#Result]#ExternalPasswordRetrieved';
    _externalPassword;
    constructor(externalPassword) {
        this._externalPassword = externalPassword;
    }
    get externalPassword() {
        return this._externalPassword;
    }
    toJSON() {
        return {
            externalPassword: this._externalPassword !== undefined ? this._externalPassword : undefined
        };
    }
    with(overrides) {
        return new Result_ExternalPasswordRetrieved('externalPassword' in overrides ? overrides.externalPassword : this._externalPassword);
    }
    static fromPlain(obj) {
        return new Result_ExternalPasswordRetrieved(obj.externalPassword);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ExternalPasswordRetrieved.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ExternalPasswordRetrieved.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ExternalPasswordRetrieved';
    baboonTypeIdentifier() {
        return Result_ExternalPasswordRetrieved.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_ExternalPasswordRetrieved.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_ExternalPasswordRetrieved.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_ExternalPasswordRetrieved.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ExternalPasswordRetrieved.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_ExternalPasswordRetrieved_JsonCodec.instance;
    }
    static binCodec() {
        return Result_ExternalPasswordRetrieved_UEBACodec.instance;
    }
}
export class Result_ExternalPasswordRetrieved_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_ExternalPasswordRetrieved_JsonCodec.lazyInstance.value) {
            return Result_ExternalPasswordRetrieved_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "externalPassword": value.externalPassword === undefined ? null : value.externalPassword,
        };
    }
    decode(ctx, json) {
        if (this !== Result_ExternalPasswordRetrieved_JsonCodec.lazyInstance.value) {
            return Result_ExternalPasswordRetrieved_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_ExternalPasswordRetrieved(obj["externalPassword"] === undefined || obj["externalPassword"] === null ? undefined : obj["externalPassword"] === undefined || obj["externalPassword"] === null ? undefined : obj["externalPassword"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ExternalPasswordRetrieved_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ExternalPasswordRetrieved_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ExternalPasswordRetrieved';
    baboonTypeIdentifier() {
        return Result_ExternalPasswordRetrieved_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ExternalPasswordRetrieved_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ExternalPasswordRetrieved_JsonCodec());
    static get instance() {
        return Result_ExternalPasswordRetrieved_JsonCodec.lazyInstance.value;
    }
}
export class Result_ExternalPasswordRetrieved_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_ExternalPasswordRetrieved_UEBACodec.lazyInstance.value) {
            Result_ExternalPasswordRetrieved_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                if (value.externalPassword === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.externalPassword);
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
            if (value.externalPassword === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.externalPassword);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== Result_ExternalPasswordRetrieved_UEBACodec.lazyInstance.value) {
            return Result_ExternalPasswordRetrieved_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const externalPassword = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Result_ExternalPasswordRetrieved(externalPassword);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ExternalPasswordRetrieved_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ExternalPasswordRetrieved_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ExternalPasswordRetrieved';
    baboonTypeIdentifier() {
        return Result_ExternalPasswordRetrieved_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ExternalPasswordRetrieved_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ExternalPasswordRetrieved_UEBACodec());
    static get instance() {
        return Result_ExternalPasswordRetrieved_UEBACodec.lazyInstance.value;
    }
}
export class Result_ArtifactManifest {
    $type = 'manure.api/[manure.api/:#Result]#ArtifactManifest';
    _manifest;
    constructor(manifest) {
        this._manifest = manifest;
    }
    get manifest() {
        return this._manifest;
    }
    toJSON() {
        return {
            manifest: this._manifest
        };
    }
    with(overrides) {
        return new Result_ArtifactManifest('manifest' in overrides ? overrides.manifest : this._manifest);
    }
    static fromPlain(obj) {
        return new Result_ArtifactManifest(obj.manifest);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ArtifactManifest.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ArtifactManifest.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ArtifactManifest';
    baboonTypeIdentifier() {
        return Result_ArtifactManifest.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_ArtifactManifest.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_ArtifactManifest.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_ArtifactManifest.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ArtifactManifest.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_ArtifactManifest_JsonCodec.instance;
    }
    static binCodec() {
        return Result_ArtifactManifest_UEBACodec.instance;
    }
}
export class Result_ArtifactManifest_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_ArtifactManifest_JsonCodec.lazyInstance.value) {
            return Result_ArtifactManifest_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "manifest": Manifest_JsonCodec.instance.encode(BaboonCodecContext.Default, value.manifest),
        };
    }
    decode(ctx, json) {
        if (this !== Result_ArtifactManifest_JsonCodec.lazyInstance.value) {
            return Result_ArtifactManifest_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_ArtifactManifest(Manifest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["manifest"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ArtifactManifest_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ArtifactManifest_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ArtifactManifest';
    baboonTypeIdentifier() {
        return Result_ArtifactManifest_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ArtifactManifest_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ArtifactManifest_JsonCodec());
    static get instance() {
        return Result_ArtifactManifest_JsonCodec.lazyInstance.value;
    }
}
export class Result_ArtifactManifest_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_ArtifactManifest_UEBACodec.lazyInstance.value) {
            Result_ArtifactManifest_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                Manifest_UEBACodec.instance.encode(ctx, value.manifest, buffer);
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
            Manifest_UEBACodec.instance.encode(ctx, value.manifest, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_ArtifactManifest_UEBACodec.lazyInstance.value) {
            return Result_ArtifactManifest_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const manifest = Manifest_UEBACodec.instance.decode(ctx, reader);
        return new Result_ArtifactManifest(manifest);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ArtifactManifest_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ArtifactManifest_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ArtifactManifest';
    baboonTypeIdentifier() {
        return Result_ArtifactManifest_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ArtifactManifest_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ArtifactManifest_UEBACodec());
    static get instance() {
        return Result_ArtifactManifest_UEBACodec.lazyInstance.value;
    }
}
export class Result_UploadProgress {
    $type = 'manure.api/[manure.api/:#Result]#UploadProgress';
    _status;
    constructor(status) {
        this._status = status;
    }
    get status() {
        return this._status;
    }
    toJSON() {
        return {
            status: this._status
        };
    }
    with(overrides) {
        return new Result_UploadProgress('status' in overrides ? overrides.status : this._status);
    }
    static fromPlain(obj) {
        return new Result_UploadProgress(obj.status);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UploadProgress.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UploadProgress.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#UploadProgress';
    baboonTypeIdentifier() {
        return Result_UploadProgress.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_UploadProgress.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_UploadProgress.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_UploadProgress.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UploadProgress.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_UploadProgress_JsonCodec.instance;
    }
    static binCodec() {
        return Result_UploadProgress_UEBACodec.instance;
    }
}
export class Result_UploadProgress_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_UploadProgress_JsonCodec.lazyInstance.value) {
            return Result_UploadProgress_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "status": UploadStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value.status),
        };
    }
    decode(ctx, json) {
        if (this !== Result_UploadProgress_JsonCodec.lazyInstance.value) {
            return Result_UploadProgress_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_UploadProgress(UploadStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["status"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UploadProgress_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UploadProgress_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#UploadProgress';
    baboonTypeIdentifier() {
        return Result_UploadProgress_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UploadProgress_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_UploadProgress_JsonCodec());
    static get instance() {
        return Result_UploadProgress_JsonCodec.lazyInstance.value;
    }
}
export class Result_UploadProgress_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_UploadProgress_UEBACodec.lazyInstance.value) {
            Result_UploadProgress_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                UploadStatus_UEBACodec.instance.encode(ctx, value.status, buffer);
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
            UploadStatus_UEBACodec.instance.encode(ctx, value.status, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_UploadProgress_UEBACodec.lazyInstance.value) {
            return Result_UploadProgress_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const status = UploadStatus_UEBACodec.instance.decode(ctx, reader);
        return new Result_UploadProgress(status);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UploadProgress_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UploadProgress_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#UploadProgress';
    baboonTypeIdentifier() {
        return Result_UploadProgress_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UploadProgress_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_UploadProgress_UEBACodec());
    static get instance() {
        return Result_UploadProgress_UEBACodec.lazyInstance.value;
    }
}
export class Result_UploadFinished {
    $type = 'manure.api/[manure.api/:#Result]#UploadFinished';
    _artifactId;
    _state;
    _contentUrl;
    constructor(artifactId, state, contentUrl) {
        this._artifactId = artifactId;
        this._state = state;
        this._contentUrl = contentUrl;
    }
    get artifactId() {
        return this._artifactId;
    }
    get state() {
        return this._state;
    }
    get contentUrl() {
        return this._contentUrl;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            state: this._state,
            contentUrl: this._contentUrl
        };
    }
    with(overrides) {
        return new Result_UploadFinished('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'state' in overrides ? overrides.state : this._state, 'contentUrl' in overrides ? overrides.contentUrl : this._contentUrl);
    }
    static fromPlain(obj) {
        return new Result_UploadFinished(obj.artifactId, obj.state, obj.contentUrl);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UploadFinished.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UploadFinished.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#UploadFinished';
    baboonTypeIdentifier() {
        return Result_UploadFinished.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_UploadFinished.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_UploadFinished.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_UploadFinished.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UploadFinished.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_UploadFinished_JsonCodec.instance;
    }
    static binCodec() {
        return Result_UploadFinished_UEBACodec.instance;
    }
}
export class Result_UploadFinished_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_UploadFinished_JsonCodec.lazyInstance.value) {
            return Result_UploadFinished_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "state": ArtifactState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "contentUrl": value.contentUrl,
        };
    }
    decode(ctx, json) {
        if (this !== Result_UploadFinished_JsonCodec.lazyInstance.value) {
            return Result_UploadFinished_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_UploadFinished(obj["artifactId"], ArtifactState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]), obj["contentUrl"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UploadFinished_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UploadFinished_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#UploadFinished';
    baboonTypeIdentifier() {
        return Result_UploadFinished_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UploadFinished_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_UploadFinished_JsonCodec());
    static get instance() {
        return Result_UploadFinished_JsonCodec.lazyInstance.value;
    }
}
export class Result_UploadFinished_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_UploadFinished_UEBACodec.lazyInstance.value) {
            Result_UploadFinished_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                ArtifactState_UEBACodec.instance.encode(ctx, value.state, buffer);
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
                BinTools.writeString(buffer, value.contentUrl);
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
            ArtifactState_UEBACodec.instance.encode(ctx, value.state, writer);
            BinTools.writeString(writer, value.contentUrl);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_UploadFinished_UEBACodec.lazyInstance.value) {
            return Result_UploadFinished_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const state = ArtifactState_UEBACodec.instance.decode(ctx, reader);
        const contentUrl = BinTools.readString(reader);
        return new Result_UploadFinished(artifactId, state, contentUrl);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UploadFinished_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UploadFinished_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#UploadFinished';
    baboonTypeIdentifier() {
        return Result_UploadFinished_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UploadFinished_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_UploadFinished_UEBACodec());
    static get instance() {
        return Result_UploadFinished_UEBACodec.lazyInstance.value;
    }
}
export class Result_GrantCreated {
    $type = 'manure.api/[manure.api/:#Result]#GrantCreated';
    _grant;
    _expiresInSeconds;
    constructor(grant, expiresInSeconds) {
        this._grant = grant;
        this._expiresInSeconds = expiresInSeconds;
    }
    get grant() {
        return this._grant;
    }
    get expiresInSeconds() {
        return this._expiresInSeconds;
    }
    toJSON() {
        return {
            grant: this._grant,
            expiresInSeconds: this._expiresInSeconds
        };
    }
    with(overrides) {
        return new Result_GrantCreated('grant' in overrides ? overrides.grant : this._grant, 'expiresInSeconds' in overrides ? overrides.expiresInSeconds : this._expiresInSeconds);
    }
    static fromPlain(obj) {
        return new Result_GrantCreated(obj.grant, obj.expiresInSeconds);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_GrantCreated.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_GrantCreated.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#GrantCreated';
    baboonTypeIdentifier() {
        return Result_GrantCreated.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_GrantCreated.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_GrantCreated.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_GrantCreated.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_GrantCreated.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_GrantCreated_JsonCodec.instance;
    }
    static binCodec() {
        return Result_GrantCreated_UEBACodec.instance;
    }
}
export class Result_GrantCreated_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_GrantCreated_JsonCodec.lazyInstance.value) {
            return Result_GrantCreated_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "grant": value.grant,
            "expiresInSeconds": value.expiresInSeconds,
        };
    }
    decode(ctx, json) {
        if (this !== Result_GrantCreated_JsonCodec.lazyInstance.value) {
            return Result_GrantCreated_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_GrantCreated(obj["grant"], BaboonJsonDecode.i32(obj["expiresInSeconds"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_GrantCreated_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_GrantCreated_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#GrantCreated';
    baboonTypeIdentifier() {
        return Result_GrantCreated_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_GrantCreated_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_GrantCreated_JsonCodec());
    static get instance() {
        return Result_GrantCreated_JsonCodec.lazyInstance.value;
    }
}
export class Result_GrantCreated_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_GrantCreated_UEBACodec.lazyInstance.value) {
            Result_GrantCreated_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeString(buffer, value.grant);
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
                BinTools.writeI32(buffer, value.expiresInSeconds);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.grant);
            BinTools.writeI32(writer, value.expiresInSeconds);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_GrantCreated_UEBACodec.lazyInstance.value) {
            return Result_GrantCreated_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const grant = BinTools.readString(reader);
        const expiresInSeconds = BinTools.readI32(reader);
        return new Result_GrantCreated(grant, expiresInSeconds);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_GrantCreated_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_GrantCreated_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#GrantCreated';
    baboonTypeIdentifier() {
        return Result_GrantCreated_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_GrantCreated_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_GrantCreated_UEBACodec());
    static get instance() {
        return Result_GrantCreated_UEBACodec.lazyInstance.value;
    }
}
export class Result_SearchResults {
    $type = 'manure.api/[manure.api/:#Result]#SearchResults';
    _page;
    constructor(page) {
        this._page = page;
    }
    get page() {
        return this._page;
    }
    toJSON() {
        return {
            page: this._page
        };
    }
    with(overrides) {
        return new Result_SearchResults('page' in overrides ? overrides.page : this._page);
    }
    static fromPlain(obj) {
        return new Result_SearchResults(obj.page);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_SearchResults.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_SearchResults.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#SearchResults';
    baboonTypeIdentifier() {
        return Result_SearchResults.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_SearchResults.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_SearchResults.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_SearchResults.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_SearchResults.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_SearchResults_JsonCodec.instance;
    }
    static binCodec() {
        return Result_SearchResults_UEBACodec.instance;
    }
}
export class Result_SearchResults_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_SearchResults_JsonCodec.lazyInstance.value) {
            return Result_SearchResults_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "page": SearchPage_JsonCodec.instance.encode(BaboonCodecContext.Default, value.page),
        };
    }
    decode(ctx, json) {
        if (this !== Result_SearchResults_JsonCodec.lazyInstance.value) {
            return Result_SearchResults_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_SearchResults(SearchPage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["page"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_SearchResults_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_SearchResults_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#SearchResults';
    baboonTypeIdentifier() {
        return Result_SearchResults_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_SearchResults_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_SearchResults_JsonCodec());
    static get instance() {
        return Result_SearchResults_JsonCodec.lazyInstance.value;
    }
}
export class Result_SearchResults_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_SearchResults_UEBACodec.lazyInstance.value) {
            Result_SearchResults_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                SearchPage_UEBACodec.instance.encode(ctx, value.page, buffer);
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
            SearchPage_UEBACodec.instance.encode(ctx, value.page, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_SearchResults_UEBACodec.lazyInstance.value) {
            return Result_SearchResults_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const page = SearchPage_UEBACodec.instance.decode(ctx, reader);
        return new Result_SearchResults(page);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_SearchResults_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_SearchResults_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#SearchResults';
    baboonTypeIdentifier() {
        return Result_SearchResults_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_SearchResults_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_SearchResults_UEBACodec());
    static get instance() {
        return Result_SearchResults_UEBACodec.lazyInstance.value;
    }
}
export class Result_ValuesInfo {
    $type = 'manure.api/[manure.api/:#Result]#ValuesInfo';
    _values;
    constructor(values) {
        this._values = values;
    }
    get values() {
        return this._values;
    }
    toJSON() {
        return {
            values: this._values
        };
    }
    with(overrides) {
        return new Result_ValuesInfo('values' in overrides ? overrides.values : this._values);
    }
    static fromPlain(obj) {
        return new Result_ValuesInfo(obj.values);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ValuesInfo.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ValuesInfo.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ValuesInfo';
    baboonTypeIdentifier() {
        return Result_ValuesInfo.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_ValuesInfo.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_ValuesInfo.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_ValuesInfo.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ValuesInfo.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_ValuesInfo_JsonCodec.instance;
    }
    static binCodec() {
        return Result_ValuesInfo_UEBACodec.instance;
    }
}
export class Result_ValuesInfo_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_ValuesInfo_JsonCodec.lazyInstance.value) {
            return Result_ValuesInfo_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "values": ArtifactValues_JsonCodec.instance.encode(BaboonCodecContext.Default, value.values),
        };
    }
    decode(ctx, json) {
        if (this !== Result_ValuesInfo_JsonCodec.lazyInstance.value) {
            return Result_ValuesInfo_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_ValuesInfo(ArtifactValues_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["values"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ValuesInfo_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ValuesInfo_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ValuesInfo';
    baboonTypeIdentifier() {
        return Result_ValuesInfo_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ValuesInfo_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ValuesInfo_JsonCodec());
    static get instance() {
        return Result_ValuesInfo_JsonCodec.lazyInstance.value;
    }
}
export class Result_ValuesInfo_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_ValuesInfo_UEBACodec.lazyInstance.value) {
            Result_ValuesInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                ArtifactValues_UEBACodec.instance.encode(ctx, value.values, buffer);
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
            ArtifactValues_UEBACodec.instance.encode(ctx, value.values, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_ValuesInfo_UEBACodec.lazyInstance.value) {
            return Result_ValuesInfo_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const values = ArtifactValues_UEBACodec.instance.decode(ctx, reader);
        return new Result_ValuesInfo(values);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_ValuesInfo_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_ValuesInfo_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#ValuesInfo';
    baboonTypeIdentifier() {
        return Result_ValuesInfo_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_ValuesInfo_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_ValuesInfo_UEBACodec());
    static get instance() {
        return Result_ValuesInfo_UEBACodec.lazyInstance.value;
    }
}
export class Result_EditHistory {
    $type = 'manure.api/[manure.api/:#Result]#EditHistory';
    _page;
    constructor(page) {
        this._page = page;
    }
    get page() {
        return this._page;
    }
    toJSON() {
        return {
            page: this._page
        };
    }
    with(overrides) {
        return new Result_EditHistory('page' in overrides ? overrides.page : this._page);
    }
    static fromPlain(obj) {
        return new Result_EditHistory(obj.page);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_EditHistory.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_EditHistory.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#EditHistory';
    baboonTypeIdentifier() {
        return Result_EditHistory.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_EditHistory.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_EditHistory.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_EditHistory.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_EditHistory.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_EditHistory_JsonCodec.instance;
    }
    static binCodec() {
        return Result_EditHistory_UEBACodec.instance;
    }
}
export class Result_EditHistory_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_EditHistory_JsonCodec.lazyInstance.value) {
            return Result_EditHistory_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "page": EditPage_JsonCodec.instance.encode(BaboonCodecContext.Default, value.page),
        };
    }
    decode(ctx, json) {
        if (this !== Result_EditHistory_JsonCodec.lazyInstance.value) {
            return Result_EditHistory_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_EditHistory(EditPage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["page"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_EditHistory_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_EditHistory_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#EditHistory';
    baboonTypeIdentifier() {
        return Result_EditHistory_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_EditHistory_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_EditHistory_JsonCodec());
    static get instance() {
        return Result_EditHistory_JsonCodec.lazyInstance.value;
    }
}
export class Result_EditHistory_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_EditHistory_UEBACodec.lazyInstance.value) {
            Result_EditHistory_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                EditPage_UEBACodec.instance.encode(ctx, value.page, buffer);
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
            EditPage_UEBACodec.instance.encode(ctx, value.page, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_EditHistory_UEBACodec.lazyInstance.value) {
            return Result_EditHistory_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const page = EditPage_UEBACodec.instance.decode(ctx, reader);
        return new Result_EditHistory(page);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_EditHistory_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_EditHistory_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#EditHistory';
    baboonTypeIdentifier() {
        return Result_EditHistory_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_EditHistory_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_EditHistory_UEBACodec());
    static get instance() {
        return Result_EditHistory_UEBACodec.lazyInstance.value;
    }
}
export class Result_Error {
    $type = 'manure.api/[manure.api/:#Result]#Error';
    _failure;
    constructor(failure) {
        this._failure = failure;
    }
    get failure() {
        return this._failure;
    }
    toJSON() {
        return {
            failure: this._failure
        };
    }
    with(overrides) {
        return new Result_Error('failure' in overrides ? overrides.failure : this._failure);
    }
    static fromPlain(obj) {
        return new Result_Error(obj.failure);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Error.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Error.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Error';
    baboonTypeIdentifier() {
        return Result_Error.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Result_Error.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Result_Error.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Result_Error.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Error.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return Result_Error_JsonCodec.instance;
    }
    static binCodec() {
        return Result_Error_UEBACodec.instance;
    }
}
export class Result_Error_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_Error_JsonCodec.lazyInstance.value) {
            return Result_Error_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "failure": Failure_JsonCodec.instance.encode(BaboonCodecContext.Default, value.failure),
        };
    }
    decode(ctx, json) {
        if (this !== Result_Error_JsonCodec.lazyInstance.value) {
            return Result_Error_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Result_Error(Failure_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["failure"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Error_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Error_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Error';
    baboonTypeIdentifier() {
        return Result_Error_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Error_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Error_JsonCodec());
    static get instance() {
        return Result_Error_JsonCodec.lazyInstance.value;
    }
}
export class Result_Error_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_Error_UEBACodec.lazyInstance.value) {
            Result_Error_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                Failure_UEBACodec.instance.encode(ctx, value.failure, buffer);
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
            Failure_UEBACodec.instance.encode(ctx, value.failure, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Result_Error_UEBACodec.lazyInstance.value) {
            return Result_Error_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const failure = Failure_UEBACodec.instance.decode(ctx, reader);
        return new Result_Error(failure);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_Error_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_Error_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#Result]#Error';
    baboonTypeIdentifier() {
        return Result_Error_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_Error_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_Error_UEBACodec());
    static get instance() {
        return Result_Error_UEBACodec.lazyInstance.value;
    }
}
export class Result_JsonCodec {
    encode(ctx, value) {
        if (this !== Result_JsonCodec.lazyInstance.value) {
            return Result_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        if (value instanceof Result_Version) {
            return { "Version": Result_Version_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_CapabilityInfo) {
            return { "CapabilityInfo": Result_CapabilityInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_Identity) {
            return { "Identity": Result_Identity_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_Ok) {
            return { "Ok": Result_Ok_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_Catalogue) {
            return { "Catalogue": Result_Catalogue_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_UploadInitialized) {
            return { "UploadInitialized": Result_UploadInitialized_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_ArtifactInfo) {
            return { "ArtifactInfo": Result_ArtifactInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_ArtifactPatched) {
            return { "ArtifactPatched": Result_ArtifactPatched_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_PasswordRotated) {
            return { "PasswordRotated": Result_PasswordRotated_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_ExternalPasswordRetrieved) {
            return { "ExternalPasswordRetrieved": Result_ExternalPasswordRetrieved_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_ArtifactManifest) {
            return { "ArtifactManifest": Result_ArtifactManifest_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_UploadProgress) {
            return { "UploadProgress": Result_UploadProgress_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_UploadFinished) {
            return { "UploadFinished": Result_UploadFinished_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_GrantCreated) {
            return { "GrantCreated": Result_GrantCreated_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_SearchResults) {
            return { "SearchResults": Result_SearchResults_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_ValuesInfo) {
            return { "ValuesInfo": Result_ValuesInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_EditHistory) {
            return { "EditHistory": Result_EditHistory_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof Result_Error) {
            return { "Error": Result_Error_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        throw new Error("Unhandled ADT branch: " + value.constructor?.name);
    }
    decode(ctx, json) {
        if (this !== Result_JsonCodec.lazyInstance.value) {
            return Result_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Version": return Result_Version_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "CapabilityInfo": return Result_CapabilityInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Identity": return Result_Identity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Ok": return Result_Ok_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Catalogue": return Result_Catalogue_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "UploadInitialized": return Result_UploadInitialized_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "ArtifactInfo": return Result_ArtifactInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "ArtifactPatched": return Result_ArtifactPatched_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "PasswordRotated": return Result_PasswordRotated_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "ExternalPasswordRetrieved": return Result_ExternalPasswordRetrieved_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "ArtifactManifest": return Result_ArtifactManifest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "UploadProgress": return Result_UploadProgress_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "UploadFinished": return Result_UploadFinished_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "GrantCreated": return Result_GrantCreated_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "SearchResults": return Result_SearchResults_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "ValuesInfo": return Result_ValuesInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "EditHistory": return Result_EditHistory_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Error": return Result_Error_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Result';
    baboonTypeIdentifier() {
        return Result_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_JsonCodec());
    static get instance() {
        return Result_JsonCodec.lazyInstance.value;
    }
}
export class Result_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Result_UEBACodec.lazyInstance.value) {
            Result_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_Version) {
            BinTools.writeByte(writer, 0);
            Result_Version_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_CapabilityInfo) {
            BinTools.writeByte(writer, 1);
            Result_CapabilityInfo_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_Identity) {
            BinTools.writeByte(writer, 2);
            Result_Identity_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_Ok) {
            BinTools.writeByte(writer, 3);
            Result_Ok_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_Catalogue) {
            BinTools.writeByte(writer, 4);
            Result_Catalogue_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_UploadInitialized) {
            BinTools.writeByte(writer, 5);
            Result_UploadInitialized_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_ArtifactInfo) {
            BinTools.writeByte(writer, 6);
            Result_ArtifactInfo_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_ArtifactPatched) {
            BinTools.writeByte(writer, 7);
            Result_ArtifactPatched_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_PasswordRotated) {
            BinTools.writeByte(writer, 8);
            Result_PasswordRotated_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_ExternalPasswordRetrieved) {
            BinTools.writeByte(writer, 9);
            Result_ExternalPasswordRetrieved_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_ArtifactManifest) {
            BinTools.writeByte(writer, 10);
            Result_ArtifactManifest_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_UploadProgress) {
            BinTools.writeByte(writer, 11);
            Result_UploadProgress_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_UploadFinished) {
            BinTools.writeByte(writer, 12);
            Result_UploadFinished_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_GrantCreated) {
            BinTools.writeByte(writer, 13);
            Result_GrantCreated_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_SearchResults) {
            BinTools.writeByte(writer, 14);
            Result_SearchResults_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_ValuesInfo) {
            BinTools.writeByte(writer, 15);
            Result_ValuesInfo_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_EditHistory) {
            BinTools.writeByte(writer, 16);
            Result_EditHistory_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof Result_Error) {
            BinTools.writeByte(writer, 17);
            Result_Error_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        throw new Error("Unhandled ADT branch: " + value.constructor?.name);
    }
    decode(ctx, reader) {
        if (this !== Result_UEBACodec.lazyInstance.value) {
            return Result_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Result_Version_UEBACodec.instance.decode(ctx, reader);
            case 1: return Result_CapabilityInfo_UEBACodec.instance.decode(ctx, reader);
            case 2: return Result_Identity_UEBACodec.instance.decode(ctx, reader);
            case 3: return Result_Ok_UEBACodec.instance.decode(ctx, reader);
            case 4: return Result_Catalogue_UEBACodec.instance.decode(ctx, reader);
            case 5: return Result_UploadInitialized_UEBACodec.instance.decode(ctx, reader);
            case 6: return Result_ArtifactInfo_UEBACodec.instance.decode(ctx, reader);
            case 7: return Result_ArtifactPatched_UEBACodec.instance.decode(ctx, reader);
            case 8: return Result_PasswordRotated_UEBACodec.instance.decode(ctx, reader);
            case 9: return Result_ExternalPasswordRetrieved_UEBACodec.instance.decode(ctx, reader);
            case 10: return Result_ArtifactManifest_UEBACodec.instance.decode(ctx, reader);
            case 11: return Result_UploadProgress_UEBACodec.instance.decode(ctx, reader);
            case 12: return Result_UploadFinished_UEBACodec.instance.decode(ctx, reader);
            case 13: return Result_GrantCreated_UEBACodec.instance.decode(ctx, reader);
            case 14: return Result_SearchResults_UEBACodec.instance.decode(ctx, reader);
            case 15: return Result_ValuesInfo_UEBACodec.instance.decode(ctx, reader);
            case 16: return Result_EditHistory_UEBACodec.instance.decode(ctx, reader);
            case 17: return Result_Error_UEBACodec.instance.decode(ctx, reader);
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Result_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Result_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Result';
    baboonTypeIdentifier() {
        return Result_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#Result';
    baboonAdtTypeIdentifier() {
        return Result_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Result_UEBACodec());
    static get instance() {
        return Result_UEBACodec.lazyInstance.value;
    }
}
