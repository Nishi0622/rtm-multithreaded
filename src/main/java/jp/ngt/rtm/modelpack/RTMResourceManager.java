package jp.ngt.rtm.modelpack;

import com.google.common.collect.Lists;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import jp.ngt.ngtlib.io.NGTLog;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.SimpleResource;
import net.minecraft.client.resources.data.IMetadataSerializer;
import net.minecraft.util.ResourceLocation;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * RTMResourceHandlerで使用
 */
@SideOnly(Side.CLIENT)
public class RTMResourceManager implements IResourceManager {
    protected final List resourcePacks = new ArrayList();
    private final IMetadataSerializer frmMetadataSerializer;
    private final File domain;

    /**
     * @param par2 ドメインフォルダ
     */
    public RTMResourceManager(IMetadataSerializer par1, File par2) {
        this.frmMetadataSerializer = par1;
        this.domain = par2;
    }

    @Override
    public Set getResourceDomains() {
        return null;
    }

    @SuppressWarnings("resource")
    @Override
    public IResource getResource(ResourceLocation par1) throws IOException {
        if (this.domain == null) {
            throw new FileNotFoundException(par1.toString());
        }

        if (this.domain.getAbsolutePath().contains(par1.getResourceDomain())) {
            InputStream stream = null;
            if (this.domain.getAbsolutePath().contains(".zip")) {
                String path = this.domain.getAbsolutePath();
                int index = path.indexOf(".zip");
                String zipPath = path.substring(0, index + 4);
                try {
                    stream = this.getInputStreamFromZip(zipPath, par1, StandardCharsets.UTF_8);
                    //zip.close();
                } catch (IOException e) {
                    e.printStackTrace();
                } catch (IllegalArgumentException e) {
                    stream = this.getInputStreamFromZip(zipPath, par1, Charset.forName("MS932"));
                }
            } else {
                File resource = new File(this.domain, par1.getResourcePath());
                stream = new FileInputStream(resource);
            }

            if (stream != null) {
                return new SimpleResource(par1, stream, null, this.frmMetadataSerializer);
            } else {
                NGTLog.debug("[RTM](Client)Can't get input stream : " + par1.getResourcePath());
            }
        }

        throw new FileNotFoundException(par1.toString());
    }

    /**
     * zipの中のファイル名の一覧 (zipのパス+文字コードごと)。<br>
     * 元は音を1つ引くたびにzipを開いて中を先頭から全部たどっていた (起動時のサウンド登録で、音の数だけ繰り返す)。
     * 名前の一覧だけ覚えておき、選び方は元と同じ (「リソースのパスに、ファイル名が含まれる」最後の1つ)。
     */
    private static final ConcurrentHashMap<String, ZipNames> ZIP_NAMES = new ConcurrentHashMap<>();
    /** falseなら毎回たどる元の動き (比べるためのスイッチ: -Dkaizpatch.soundZipIndex=false) */
    private static final boolean USE_ZIP_NAMES = !"false".equals(System.getProperty("kaizpatch.soundZipIndex"));

    private static final class ZipNames {
        final long size;
        final long modified;
        /** 元のやり方だとこの文字コードでは名前が読めず、IllegalArgumentExceptionになるzip */
        final boolean malformed;
        final String[] entryNames;
        final String[] fileNames;

        ZipNames(long size, long modified, boolean malformed, String[] entryNames, String[] fileNames) {
            this.size = size;
            this.modified = modified;
            this.malformed = malformed;
            this.entryNames = entryNames;
            this.fileNames = fileNames;
        }
    }

    private static ZipNames getZipNames(String zipPath, Charset encoding) throws IOException {
        File file = new File(zipPath);
        long size = file.length();
        long modified = file.lastModified();
        String key = encoding.name() + '|' + zipPath;
        ZipNames names = ZIP_NAMES.get(key);
        if (names != null && names.size == size && names.modified == modified) {
            return names;
        }

        List<String> entryNames = new ArrayList<>();
        List<String> fileNames = new ArrayList<>();
        boolean malformed = false;
        try (ZipFile zip = new ZipFile(zipPath, encoding)) {
            Enumeration<? extends ZipEntry> enu = zip.entries();
            while (enu.hasMoreElements()) {
                ZipEntry ze = enu.nextElement();
                if (!ze.isDirectory()) {
                    entryNames.add(ze.getName());
                    fileNames.add(new File(zipPath, ze.getName()).getName());
                }
            }
        } catch (IllegalArgumentException e) {
            malformed = true;
        }
        names = new ZipNames(size, modified, malformed, entryNames.toArray(new String[0]), fileNames.toArray(new String[0]));
        ZIP_NAMES.put(key, names);
        return names;
    }

    private InputStream getInputStreamFromZip(String zipPath, ResourceLocation par1, Charset encoding) throws IOException {
        if (USE_ZIP_NAMES) {
            ZipNames names = getZipNames(zipPath, encoding);
            if (names.malformed) {
                throw new IllegalArgumentException("MALFORMED");//元と同じく、呼び出し側が別の文字コードで読み直す
            }
            String resourcePath = par1.getResourcePath();
            String found = null;
            for (int i = 0; i < names.fileNames.length; ++i) {
                if (resourcePath.contains(names.fileNames[i])) {
                    found = names.entryNames[i];
                }
            }
            if (found == null) {
                return null;
            }
            //元と同じく、zipは閉じない (返したストリームが使い終わるまで開いている必要がある)
            ZipFile zip = new ZipFile(zipPath, encoding);
            ZipEntry ze = zip.getEntry(found);
            if (ze != null) {
                return zip.getInputStream(ze);
            }
            zip.close();
            //名前で引けなかった (ありえないはず) ときは、元のやり方で探す
        }

        InputStream stream = null;
        ZipFile zip = new ZipFile(zipPath, encoding);
        Enumeration<? extends ZipEntry> enu = zip.entries();
        while (enu.hasMoreElements()) {
            ZipEntry ze = enu.nextElement();
            if (!ze.isDirectory()) {
                File fileInZip = new File(zipPath, ze.getName());
                if (par1.getResourcePath().contains(fileInZip.getName())) {
                    stream = zip.getInputStream(ze);
                }
            }
        }
        return stream;
    }

    @Override
    public List getAllResources(ResourceLocation par1) throws IOException {
        ArrayList list = Lists.newArrayList();
        list.add(this.getResource(par1));
        if (!list.isEmpty()) {
            return list;
        }
        throw new FileNotFoundException(par1.toString());
    }
}