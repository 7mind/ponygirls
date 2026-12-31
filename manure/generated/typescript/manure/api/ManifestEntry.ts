import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export type ManifestEntry = ManifestEntry_File | ManifestEntry_Directory

export const ManifestEntry = {
    BaboonDomainVersion: '1.0.0',
    BaboonDomainIdentifier: 'manure.api',
    BaboonTypeIdentifier: 'manure.api/:#ManifestEntry',
    BaboonSameInVersions: ["1.0.0"],
    BaboonForwardReadable: { "1.0.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'manure.api/:#ManifestEntry',
    jsonCodec(): ManifestEntry_JsonCodec {
        return ManifestEntry_JsonCodec.instance
    },
    binCodec(): ManifestEntry_UEBACodec {
        return ManifestEntry_UEBACodec.instance
    }
} as const

export class ManifestEntry_File implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#ManifestEntry]#File' as const;
    private readonly _path: string;
    private readonly _size: bigint;
    private readonly _sha256: string;

    constructor(path: string, size: bigint, sha256: string) {
        this._path = path
        this._size = size
        this._sha256 = sha256
    }

    public get path(): string {
        return this._path;
    }
    public get size(): bigint {
        return this._size;
    }
    public get sha256(): string {
        return this._sha256;
    }

    public toJSON(): Record<string, unknown> {
        return {
            path: this._path,
            size: this._size,
            sha256: this._sha256
        };
    }

    public with(overrides: {path?: string; size?: bigint; sha256?: string}): ManifestEntry_File {
        return new ManifestEntry_File(
            'path' in overrides ? overrides.path! : this._path,
            'size' in overrides ? overrides.size! : this._size,
            'sha256' in overrides ? overrides.sha256! : this._sha256
        );
    }

    public static fromPlain(obj: {path: string; size: bigint; sha256: string}): ManifestEntry_File {
        return new ManifestEntry_File(
            obj.path,
            obj.size,
            obj.sha256
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManifestEntry_File.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ManifestEntry_File.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#ManifestEntry]#File'
    public baboonTypeIdentifier() {
        return ManifestEntry_File.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ManifestEntry_File.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ManifestEntry_File.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ManifestEntry_File.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonAdtTypeIdentifier() {
        return ManifestEntry_File.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ManifestEntry_File_JsonCodec {
        return ManifestEntry_File_JsonCodec.instance
    }
    public static binCodec(): ManifestEntry_File_UEBACodec {
        return ManifestEntry_File_UEBACodec.instance
    }
}

export class ManifestEntry_File_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ManifestEntry_File): unknown {
        if (this !== ManifestEntry_File_JsonCodec.lazyInstance.value) {
          return ManifestEntry_File_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "path": value.path,
            "size": value.size.toString(),
            "sha256": value.sha256,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ManifestEntry_File {
        if (this !== ManifestEntry_File_JsonCodec .lazyInstance.value) {
            return ManifestEntry_File_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ManifestEntry_File (
            obj["path"] as string,
            BaboonJsonDecode.i64(obj["size"]),
            obj["sha256"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManifestEntry_File_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ManifestEntry_File_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#ManifestEntry]#File'
    public baboonTypeIdentifier() {
        return ManifestEntry_File_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonAdtTypeIdentifier() {
        return ManifestEntry_File_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManifestEntry_File_JsonCodec())
    public static get instance(): ManifestEntry_File_JsonCodec {
        return ManifestEntry_File_JsonCodec.lazyInstance.value
    }
}

export class ManifestEntry_File_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ManifestEntry_File, writer: BaboonBinWriter): void {
        if (this !== ManifestEntry_File_UEBACodec.lazyInstance.value) {
            ManifestEntry_File_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.path);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.size);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.sha256);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.path);
            BinTools.writeI64(writer, value.size);
            BinTools.writeString(writer, value.sha256);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ManifestEntry_File {
        if (this !== ManifestEntry_File_UEBACodec .lazyInstance.value) {
            return ManifestEntry_File_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = BinTools.readString(reader);
        const size = BinTools.readI64(reader);
        const sha256 = BinTools.readString(reader);
        return new ManifestEntry_File(
            path,
            size,
            sha256,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManifestEntry_File_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ManifestEntry_File_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#ManifestEntry]#File'
    public baboonTypeIdentifier() {
        return ManifestEntry_File_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonAdtTypeIdentifier() {
        return ManifestEntry_File_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManifestEntry_File_UEBACodec())
    public static get instance(): ManifestEntry_File_UEBACodec {
        return ManifestEntry_File_UEBACodec.lazyInstance.value
    }
}

export class ManifestEntry_Directory implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'manure.api/[manure.api/:#ManifestEntry]#Directory' as const;
    private readonly _path: string;

    constructor(path: string) {
        this._path = path
    }

    public get path(): string {
        return this._path;
    }

    public toJSON(): Record<string, unknown> {
        return {
            path: this._path
        };
    }

    public with(overrides: {path?: string}): ManifestEntry_Directory {
        return new ManifestEntry_Directory(
            'path' in overrides ? overrides.path! : this._path
        );
    }

    public static fromPlain(obj: {path: string}): ManifestEntry_Directory {
        return new ManifestEntry_Directory(
            obj.path
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManifestEntry_Directory.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ManifestEntry_Directory.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#ManifestEntry]#Directory'
    public baboonTypeIdentifier() {
        return ManifestEntry_Directory.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ManifestEntry_Directory.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ManifestEntry_Directory.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ManifestEntry_Directory.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonAdtTypeIdentifier() {
        return ManifestEntry_Directory.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ManifestEntry_Directory_JsonCodec {
        return ManifestEntry_Directory_JsonCodec.instance
    }
    public static binCodec(): ManifestEntry_Directory_UEBACodec {
        return ManifestEntry_Directory_UEBACodec.instance
    }
}

export class ManifestEntry_Directory_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ManifestEntry_Directory): unknown {
        if (this !== ManifestEntry_Directory_JsonCodec.lazyInstance.value) {
          return ManifestEntry_Directory_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "path": value.path,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ManifestEntry_Directory {
        if (this !== ManifestEntry_Directory_JsonCodec .lazyInstance.value) {
            return ManifestEntry_Directory_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ManifestEntry_Directory (
            obj["path"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManifestEntry_Directory_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ManifestEntry_Directory_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#ManifestEntry]#Directory'
    public baboonTypeIdentifier() {
        return ManifestEntry_Directory_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonAdtTypeIdentifier() {
        return ManifestEntry_Directory_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManifestEntry_Directory_JsonCodec())
    public static get instance(): ManifestEntry_Directory_JsonCodec {
        return ManifestEntry_Directory_JsonCodec.lazyInstance.value
    }
}

export class ManifestEntry_Directory_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ManifestEntry_Directory, writer: BaboonBinWriter): void {
        if (this !== ManifestEntry_Directory_UEBACodec.lazyInstance.value) {
            ManifestEntry_Directory_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.path);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.path);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ManifestEntry_Directory {
        if (this !== ManifestEntry_Directory_UEBACodec .lazyInstance.value) {
            return ManifestEntry_Directory_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = BinTools.readString(reader);
        return new ManifestEntry_Directory(
            path,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManifestEntry_Directory_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ManifestEntry_Directory_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/[manure.api/:#ManifestEntry]#Directory'
    public baboonTypeIdentifier() {
        return ManifestEntry_Directory_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonAdtTypeIdentifier() {
        return ManifestEntry_Directory_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManifestEntry_Directory_UEBACodec())
    public static get instance(): ManifestEntry_Directory_UEBACodec {
        return ManifestEntry_Directory_UEBACodec.lazyInstance.value
    }
}


export class ManifestEntry_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ManifestEntry): unknown {
        if (this !== ManifestEntry_JsonCodec.lazyInstance.value) {
          return ManifestEntry_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof ManifestEntry_File) {
                return { "File": ManifestEntry_File_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ManifestEntry_Directory) {
                return { "Directory": ManifestEntry_Directory_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ManifestEntry {
        if (this !== ManifestEntry_JsonCodec .lazyInstance.value) {
            return ManifestEntry_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "File": return ManifestEntry_File_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Directory": return ManifestEntry_Directory_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManifestEntry_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ManifestEntry_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonTypeIdentifier() {
        return ManifestEntry_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonAdtTypeIdentifier() {
        return ManifestEntry_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManifestEntry_JsonCodec())
    public static get instance(): ManifestEntry_JsonCodec {
        return ManifestEntry_JsonCodec.lazyInstance.value
    }
}

export class ManifestEntry_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ManifestEntry, writer: BaboonBinWriter): void {
        if (this !== ManifestEntry_UEBACodec.lazyInstance.value) {
            ManifestEntry_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof ManifestEntry_File) {
                BinTools.writeByte(writer, 0);
                ManifestEntry_File_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ManifestEntry_Directory) {
                BinTools.writeByte(writer, 1);
                ManifestEntry_Directory_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ManifestEntry {
        if (this !== ManifestEntry_UEBACodec .lazyInstance.value) {
            return ManifestEntry_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return ManifestEntry_File_UEBACodec.instance.decode(ctx, reader)
                case 1: return ManifestEntry_Directory_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManifestEntry_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ManifestEntry_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonTypeIdentifier() {
        return ManifestEntry_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'manure.api/:#ManifestEntry'
    public baboonAdtTypeIdentifier() {
        return ManifestEntry_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManifestEntry_UEBACodec())
    public static get instance(): ManifestEntry_UEBACodec {
        return ManifestEntry_UEBACodec.lazyInstance.value
    }
}