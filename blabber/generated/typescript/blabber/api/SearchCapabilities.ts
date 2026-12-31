import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchMode, SearchMode_JsonCodec, SearchMode_UEBACodec} from './SearchMode.js'

export class SearchCapabilities implements BaboonGeneratedLatest {
    private readonly _modes: Array<SearchMode>;
    private readonly _directModes: Array<SearchMode>;

    constructor(modes: Array<SearchMode>, directModes: Array<SearchMode>) {
        this._modes = modes
        this._directModes = directModes
    }

    public get modes(): Array<SearchMode> {
        return this._modes;
    }
    public get directModes(): Array<SearchMode> {
        return this._directModes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            modes: this._modes,
            directModes: this._directModes
        };
    }

    public with(overrides: {modes?: Array<SearchMode>; directModes?: Array<SearchMode>}): SearchCapabilities {
        return new SearchCapabilities(
            'modes' in overrides ? overrides.modes! : this._modes,
            'directModes' in overrides ? overrides.directModes! : this._directModes
        );
    }

    public static fromPlain(obj: {modes: Array<SearchMode>; directModes: Array<SearchMode>}): SearchCapabilities {
        return new SearchCapabilities(
            obj.modes,
            obj.directModes
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchCapabilities.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchCapabilities.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchCapabilities'
    public baboonTypeIdentifier() {
        return SearchCapabilities.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SearchCapabilities.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SearchCapabilities.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return SearchCapabilities.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchCapabilities_JsonCodec {
        return SearchCapabilities_JsonCodec.instance
    }
    public static binCodec(): SearchCapabilities_UEBACodec {
        return SearchCapabilities_UEBACodec.instance
    }
}

export class SearchCapabilities_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchCapabilities): unknown {
        if (this !== SearchCapabilities_JsonCodec.lazyInstance.value) {
          return SearchCapabilities_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "modes": Array.from(value.modes).map(item => SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "directModes": Array.from(value.directModes).map(item => SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchCapabilities {
        if (this !== SearchCapabilities_JsonCodec .lazyInstance.value) {
            return SearchCapabilities_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchCapabilities (
            (obj["modes"] as unknown[]).map(item => SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["directModes"] as unknown[]).map(item => SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchCapabilities_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchCapabilities_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchCapabilities'
    public baboonTypeIdentifier() {
        return SearchCapabilities_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchCapabilities_JsonCodec())
    public static get instance(): SearchCapabilities_JsonCodec {
        return SearchCapabilities_JsonCodec.lazyInstance.value
    }
}

export class SearchCapabilities_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchCapabilities, writer: BaboonBinWriter): void {
        if (this !== SearchCapabilities_UEBACodec.lazyInstance.value) {
            SearchCapabilities_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.modes).length);
            for (const item of value.modes) {
                SearchMode_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.directModes).length);
            for (const item of value.directModes) {
                SearchMode_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.modes).length);
            for (const item of value.modes) {
                SearchMode_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.directModes).length);
            for (const item of value.directModes) {
                SearchMode_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchCapabilities {
        if (this !== SearchCapabilities_UEBACodec .lazyInstance.value) {
            return SearchCapabilities_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const modes = Array.from({ length: BinTools.readCount(reader) }, () => SearchMode_UEBACodec.instance.decode(ctx, reader));
        const directModes = Array.from({ length: BinTools.readCount(reader) }, () => SearchMode_UEBACodec.instance.decode(ctx, reader));
        return new SearchCapabilities(
            modes,
            directModes,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchCapabilities_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchCapabilities_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchCapabilities'
    public baboonTypeIdentifier() {
        return SearchCapabilities_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchCapabilities_UEBACodec())
    public static get instance(): SearchCapabilities_UEBACodec {
        return SearchCapabilities_UEBACodec.lazyInstance.value
    }
}